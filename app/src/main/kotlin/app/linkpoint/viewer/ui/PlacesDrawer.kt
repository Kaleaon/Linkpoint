package app.linkpoint.viewer.ui

import android.content.ClipData
import android.content.Context
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddLocationAlt
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryItemPropertiesUpdate
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.LandmarkDestinationFolder
import app.linkpoint.core.model.LandmarkFolderNode
import app.linkpoint.core.model.LandmarkFolderTree
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.net.MapBlockInfo
import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.LandmarkAssetData
import app.linkpoint.core.tools.LandmarkAssetParser
import app.linkpoint.core.tools.MapTiles
import app.linkpoint.core.tools.PairingPayloadCodec
import app.linkpoint.core.tools.ResolvedLandmark
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.AccessibleModalOverlayHost
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LinkpointSnackbarHost
import app.linkpoint.viewer.ui.components.LinkpointStateBlock
import app.linkpoint.viewer.ui.components.LocalPanelHeaderFocusRequester
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import app.linkpoint.viewer.ui.components.PredictiveBackDefaults
import app.linkpoint.viewer.ui.components.PredictiveBackDrawerContainer
import app.linkpoint.viewer.ui.components.RegionHealthBadge
import app.linkpoint.viewer.ui.components.StatePrimitivesDefaults
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedClickableSurface
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.ThemedToolPanelCollapseButton
import app.linkpoint.viewer.ui.components.accessibleOverlayPane
import app.linkpoint.viewer.ui.components.linkpointExpandableSemantics
import app.linkpoint.viewer.ui.components.rememberReducedMotionEnabled
import app.linkpoint.viewer.ui.components.showUndoSnackbar
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import app.linkpoint.viewer.ui.qr.QrPairingSheet
import app.linkpoint.viewer.ui.qr.QrSummaryRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

enum class PlacesTab {
    FAVORITES,
    LANDMARKS,
    HISTORY,
    DESTINATIONS,
}

internal data class QuickTeleportTarget(
    val region: String,
    val x: Float,
    val y: Float,
    val z: Float,
)

internal enum class HistoryDateBucket {
    TODAY,
    YESTERDAY,
    EARLIER,
}

internal data class HistoryDateSection(
    val bucket: HistoryDateBucket,
    val entries: List<TeleportHistoryEntry>,
)

internal sealed interface LandmarkTreeDisplayRow {
    val stableKey: String

    data class FolderRow(
        val node: LandmarkFolderNode,
        val expanded: Boolean,
    ) : LandmarkTreeDisplayRow {
        override val stableKey: String = "folder_${node.folderId ?: "other"}"
    }

    data class LandmarkItemRow(
        val item: InventoryItem,
        val indentLevel: Int,
        val folderPath: String?,
    ) : LandmarkTreeDisplayRow {
        override val stableKey: String = "item_${item.id}"
    }
}

internal object PlacesUiLogic {
    fun destinationsUrlForGrid(grid: Grid): String = selectHttpsSplashUrl(grid.destinationsUrl)

    fun availableTabs(
        @Suppress("UNUSED_PARAMETER") destinationsUrl: String = "",
    ): List<PlacesTab> = listOf(PlacesTab.FAVORITES, PlacesTab.LANDMARKS, PlacesTab.HISTORY, PlacesTab.DESTINATIONS)

    fun resolveSelectedTab(
        current: PlacesTab,
        @Suppress("UNUSED_PARAMETER") destinationsUrl: String = "",
    ): PlacesTab = current

    fun parseQuickTeleportInput(raw: String): QuickTeleportTarget? {
        val parsed = SlurlParser.parse(raw) ?: return null
        return QuickTeleportTarget(
            region = parsed.region,
            x = parsed.x.toFloat(),
            y = parsed.y.toFloat(),
            z = parsed.z.toFloat(),
        )
    }

    fun canExecuteLocationTeleport(
        connectionState: ConnectionState,
        rlvaEnabled: Boolean,
        canTeleportLocation: Boolean,
    ): Boolean = connectionState == ConnectionState.CONNECTED && (!rlvaEnabled || canTeleportLocation)

    fun shouldShowFavoritesBar(
        isZen: Boolean,
        showFavoritesBarPref: Boolean,
        rlvaEnabled: Boolean,
        canTeleportLandmark: Boolean,
    ): Boolean = !isZen && showFavoritesBarPref && (!rlvaEnabled || canTeleportLandmark)

    fun isLandmarkPinned(
        item: InventoryItem,
        favorites: List<InventoryItem>,
        inv: InventoryState,
    ): Boolean {
        val targetAsset = inv.resolveItem(item).assetId
        return favorites.any { fav ->
            val favAsset = inv.resolveItem(fav).assetId
            fav.id == item.id ||
                (targetAsset != null && favAsset == targetAsset) ||
                (
                    fav.name.equals(item.name, ignoreCase = true) &&
                        fav.description.equals(item.description, ignoreCase = true)
                    )
        }
    }

    fun filterLandmarks(landmarks: List<InventoryItem>, query: String): List<InventoryItem> {
        val q = query.trim()
        if (q.isEmpty()) return landmarks
        return landmarks.filter {
            it.name.contains(q, ignoreCase = true) || it.description.contains(q, ignoreCase = true)
        }
    }

    const val MAX_LANDMARK_NAME_LENGTH = 63
    const val MAX_LANDMARK_DESCRIPTION_LENGTH = 127

    fun sanitizeLandmarkName(raw: String): String = raw.trim().take(MAX_LANDMARK_NAME_LENGTH)

    fun sanitizeLandmarkDescription(raw: String): String = raw.trim().take(MAX_LANDMARK_DESCRIPTION_LENGTH)

    fun defaultLandmarkName(
        regionName: String,
        parcelName: String?,
        x: Int,
        y: Int,
        z: Int,
    ): String {
        val cleanParcel = parcelName?.trim()?.takeIf { it.isNotEmpty() }
        val base = if (cleanParcel != null) {
            "$cleanParcel, $regionName ($x, $y, $z)"
        } else {
            "$regionName ($x, $y, $z)"
        }
        return base.take(MAX_LANDMARK_NAME_LENGTH)
    }

    fun canSaveLandmarkHere(
        isConnected: Boolean,
        regionName: String?,
    ): Boolean = isConnected && !regionName.isNullOrBlank()

    fun hasTrashFolder(inv: InventoryState): Boolean = inv.trashFolderId() != null

    fun isPendingResolution(resolved: ResolvedLandmark?): Boolean = resolved?.status == ResolvedLandmark.Status.PENDING

    /**
     * Resolve a Favorites inventory link (`assetType == 24`) to its underlying landmark item
     * so edits and deletes operate cleanly on the backing inventory entry.
     */
    fun resolveEditableLandmarkTarget(
        item: InventoryItem,
        inv: InventoryState,
    ): InventoryItem = inv.resolveItem(item)

    /**
     * Returns `true` when [item] (and its resolved target if it is an inventory link) resides in
     * the resident's writable personal inventory rather than the read-only grid Library.
     */
    fun canMutateLandmark(
        item: InventoryItem,
        inv: InventoryState,
    ): Boolean {
        val resolved = inv.resolveItem(item)
        return !inv.isLibraryItem(item) && !inv.isLibraryItem(resolved)
    }

    /**
     * Format a `(displayLabel, slurl)` pair from a [ResolvedLandmark] (or fallback name/description
     * location hint on [fallbackItem]). Returns `null` when the region name is unavailable or fails
     * SLurl validation.
     */
    fun formatLandmarkSlurl(
        resolved: ResolvedLandmark?,
        fallbackItem: InventoryItem? = null,
        gridHost: String? = null,
    ): Pair<String, String>? {
        val regionName = resolved?.regionName?.takeIf { it.isNotBlank() }
        if (regionName != null) {
            val sx = resolved.localX.toInt()
            val sy = resolved.localY.toInt()
            val sz = resolved.localZ.toInt()
            val slurl = PairingPayloadCodec.encodeSlurl(
                regionName = regionName,
                x = sx,
                y = sy,
                z = sz,
                gridHost = gridHost,
            ) ?: return null
            return "$regionName ($sx, $sy, $sz)" to slurl
        }
        val hint = fallbackItem?.let { LandmarkAssetParser.parseLocationHint(it.name, it.description) }
            ?: return null
        val sx = hint.localX.toInt()
        val sy = hint.localY.toInt()
        val sz = hint.localZ.toInt()
        val slurl = PairingPayloadCodec.encodeSlurl(
            regionName = hint.regionName,
            x = sx,
            y = sy,
            z = sz,
            gridHost = gridHost,
        ) ?: return null
        return "${hint.regionName} ($sx, $sy, $sz)" to slurl
    }

    fun reorderFavoriteIds(
        currentIds: List<UUID>,
        itemId: UUID,
        delta: Int,
    ): List<UUID> {
        if (currentIds.size < 2 || delta == 0) return currentIds
        val index = currentIds.indexOf(itemId)
        if (index < 0) return currentIds
        val target = (index + delta).coerceIn(0, currentIds.lastIndex)
        if (target == index) return currentIds
        val mutable = currentIds.toMutableList()
        val moved = mutable.removeAt(index)
        mutable.add(target, moved)
        return mutable
    }

    fun filterHistory(
        entries: List<TeleportHistoryEntry>,
        query: String,
    ): List<TeleportHistoryEntry> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return entries
        return entries.filter { it.matchesQuery(trimmed) }
    }

    fun groupHistoryByDate(
        entries: List<TeleportHistoryEntry>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): List<HistoryDateSection> {
        if (entries.isEmpty()) return emptyList()
        val todayDate = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val startOfTodayMs = todayDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val startOfYesterdayMs = todayDate.minusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()

        val today = ArrayList<TeleportHistoryEntry>()
        val yesterday = ArrayList<TeleportHistoryEntry>()
        val earlier = ArrayList<TeleportHistoryEntry>()
        for (entry in entries) {
            when {
                entry.timestampMs >= startOfTodayMs -> today += entry
                entry.timestampMs >= startOfYesterdayMs -> yesterday += entry
                else -> earlier += entry
            }
        }
        return buildList {
            if (today.isNotEmpty()) add(HistoryDateSection(HistoryDateBucket.TODAY, today))
            if (yesterday.isNotEmpty()) add(HistoryDateSection(HistoryDateBucket.YESTERDAY, yesterday))
            if (earlier.isNotEmpty()) add(HistoryDateSection(HistoryDateBucket.EARLIER, earlier))
        }
    }

    fun flattenLandmarkTreeForDisplay(
        tree: LandmarkFolderTree,
        expandedFolderIds: Set<UUID>,
        otherExpanded: Boolean,
    ): List<LandmarkTreeDisplayRow> {
        val rows = ArrayList<LandmarkTreeDisplayRow>()
        for (item in tree.rootLandmarks) {
            rows += LandmarkTreeDisplayRow.LandmarkItemRow(
                item = item,
                indentLevel = 0,
                folderPath = tree.folderPathByItemId[item.id],
            )
        }
        fun visit(node: LandmarkFolderNode) {
            val isExpanded = node.folderId != null && node.folderId in expandedFolderIds
            rows += LandmarkTreeDisplayRow.FolderRow(node = node, expanded = isExpanded)
            if (isExpanded) {
                for (item in node.directLandmarks) {
                    rows += LandmarkTreeDisplayRow.LandmarkItemRow(
                        item = item,
                        indentLevel = node.depth + 1,
                        folderPath = node.path,
                    )
                }
                for (child in node.subfolders) {
                    visit(child)
                }
            }
        }
        for (folder in tree.subfolders) {
            visit(folder)
        }
        tree.otherFoldersNode?.let { otherNode ->
            rows += LandmarkTreeDisplayRow.FolderRow(node = otherNode, expanded = otherExpanded)
            if (otherExpanded) {
                for (item in otherNode.directLandmarks) {
                    rows += LandmarkTreeDisplayRow.LandmarkItemRow(
                        item = item,
                        indentLevel = 1,
                        folderPath = tree.folderPathByItemId[item.id],
                    )
                }
            }
        }
        return rows
    }

    /**
     * Returns `true` when [item] belongs to [inv] and is not an embedded notecard landmark
     * (`parentId == Messages.NULL_UUID`), so `pinLandmarkToFavorites` / `unpinLandmarkFromFavorites`
     * can safely operate on it.
     */
    fun canToggleLandmarkFavorite(
        item: InventoryItem,
        inv: InventoryState,
    ): Boolean = item.parentId != Messages.NULL_UUID && inv.findItem(item.id) != null

    /**
     * Synchronously resolve a cached [ResolvedLandmarkDestination] from [resolvedLandmarks] for
     * [item] (or its resolved inventory link target).
     */
    fun resolveCachedLandmarkDestination(
        item: InventoryItem,
        inv: InventoryState,
        resolvedLandmarks: Map<UUID, ResolvedLandmark>,
        gridHost: String? = null,
    ): ResolvedLandmarkDestination? {
        val target = resolveEditableLandmarkTarget(item, inv)
        val cached = resolvedLandmarks[item.id] ?: resolvedLandmarks[target.id] ?: return null
        val regionName = cached.regionName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val formatted = formatLandmarkSlurl(cached, fallbackItem = null, gridHost = gridHost) ?: return null
        return ResolvedLandmarkDestination(
            destination = SlurlDestination(
                region = regionName,
                x = cached.localX.toInt(),
                y = cached.localY.toInt(),
                z = cached.localZ.toInt(),
                gridHost = gridHost,
            ),
            slurl = formatted.second,
        )
    }

    /**
     * Resolve a landmark's [SlurlDestination] and formatted SLurl using the shared fallback chain:
     * 1. Cached [resolvedLandmarks] entry for [item] or its resolved link target.
     * 2. Live [fetchLandmarkAsset] matched against [mapBlocks], [currentRegion], or name/description hint.
     * 3. Direct [LandmarkAssetParser.parseLocationHint] on [item] or its resolved link target.
     */
    suspend fun resolveLandmarkDestination(
        item: InventoryItem,
        inv: InventoryState,
        resolvedLandmarks: Map<UUID, ResolvedLandmark>,
        mapBlocks: Map<Pair<Int, Int>, MapBlockInfo>,
        currentRegion: RegionInfo?,
        fetchLandmarkAsset: suspend (UUID) -> LandmarkAssetData?,
        gridHost: String? = null,
    ): ResolvedLandmarkDestination? {
        resolveCachedLandmarkDestination(
            item = item,
            inv = inv,
            resolvedLandmarks = resolvedLandmarks,
            gridHost = gridHost,
        )?.let { return it }

        val target = resolveEditableLandmarkTarget(item, inv)
        val assetId = target.assetId ?: item.assetId
        if (assetId != null) {
            val assetData = try {
                fetchLandmarkAsset(assetId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (assetData != null) {
                val blockName = if (assetData.gridX != null && assetData.gridY != null) {
                    mapBlocks[assetData.gridX to assetData.gridY]?.name?.takeIf { it.isNotBlank() }
                } else {
                    null
                }
                val currentRegionName = currentRegion?.takeIf { it.handle == assetData.regionHandle }
                    ?.name
                    ?.takeIf { it.isNotBlank() }
                val hintRegion = LandmarkAssetParser.parseLocationHint(item.name, item.description)?.regionName
                    ?: LandmarkAssetParser.parseLocationHint(target.name, target.description)?.regionName
                val regionName = blockName ?: currentRegionName ?: hintRegion
                if (regionName != null) {
                    val sx = assetData.localX.toInt()
                    val sy = assetData.localY.toInt()
                    val sz = assetData.localZ.toInt()
                    val slurl = PairingPayloadCodec.encodeSlurl(
                        regionName = regionName,
                        x = sx,
                        y = sy,
                        z = sz,
                        gridHost = gridHost,
                    )
                    if (slurl != null) {
                        return ResolvedLandmarkDestination(
                            destination = SlurlDestination(
                                region = regionName,
                                x = sx,
                                y = sy,
                                z = sz,
                                gridHost = gridHost,
                            ),
                            slurl = slurl,
                        )
                    }
                }
            }
        }

        val fallbackItem = if (LandmarkAssetParser.parseLocationHint(item.name, item.description) != null) {
            item
        } else {
            target
        }
        val hint = LandmarkAssetParser.parseLocationHint(fallbackItem.name, fallbackItem.description) ?: return null
        val formatted = formatLandmarkSlurl(resolved = null, fallbackItem = fallbackItem, gridHost = gridHost)
            ?: return null
        return ResolvedLandmarkDestination(
            destination = SlurlDestination(
                region = hint.regionName,
                x = hint.localX.toInt(),
                y = hint.localY.toInt(),
                z = hint.localZ.toInt(),
                gridHost = gridHost,
            ),
            slurl = formatted.second,
        )
    }
}

internal data class ResolvedLandmarkDestination(
    val destination: SlurlDestination,
    val slurl: String,
)

/**
 * Collapsible global Favorites bar rendered inside `Root.kt`'s `activeContent` so all
 * `NavChrome` layout packs inherit one-tap landmark teleports without per-shell duplication.
 */
@Composable
fun FavoritesBar(
    host: ViewerHost,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val sessionState by host.session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val favorites by host.session.favoriteLandmarks.collectAsState()
    val inv by host.session.inventory.collectAsState()

    LaunchedEffect(isConnected) {
        if (isConnected) {
            val _ = runConnectedSessionAction(host.session) {
                host.session.loadPlacesFolders()
            }
        }
    }

    ThemedSurface(
        role = ThemedSurfaceRole.PANEL,
        modifier = modifier
            .fillMaxWidth()
            .testTag("favorites_bar"),
        containerColor = cs.surfaceContainerLow,
        tonalElevation = 1.dp,
        useDefaultBorder = false,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            val density = LocalLinkpointLook.current.densityTokens
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = density.cardPadding, vertical = density.rowVerticalPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
            ) {
                if (favorites.isEmpty()) {
                    ThemedClickableSurface(
                        onClick = host::openPlacesDrawer,
                        shape = LocalLinkpointLook.current.chipShape,
                        color = cs.surfaceContainerHigh,
                        border = BorderStroke(LocalLinkpointLook.current.controlBorderWidth, cs.outlineVariant.copy(alpha = 0.6f)),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("favorites_bar_empty_chip"),
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(
                                text = stringResource(R.string.world_places_no_favorites_chip),
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                } else {
                    LazyRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
                        contentPadding = PaddingValues(end = 4.dp),
                    ) {
                        items(favorites, key = { it.id }) { item ->
                            val resolvedAssetId = remember(item, inv) {
                                inv.resolveItem(item).assetId ?: item.assetId
                            }
                            ThemedClickableSurface(
                                onClick = {
                                    if (resolvedAssetId != null) {
                                        val _ = runConnectedSessionAction(host.session) {
                                            host.session.teleportToLandmark(resolvedAssetId, item.name)
                                        }
                                    }
                                },
                                enabled = isConnected && resolvedAssetId != null,
                                shape = LocalLinkpointLook.current.chipShape,
                                color = cs.surfaceContainerHigh,
                                border = BorderStroke(LocalLinkpointLook.current.controlBorderWidth, cs.outlineVariant.copy(alpha = 0.6f)),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("favorites_bar_chip_${item.id}"),
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = item.name,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = cs.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }

                // Trailing Places pill button matching Stitch design
                ThemedClickableSurface(
                    onClick = host::openPlacesDrawer,
                    shape = LocalLinkpointLook.current.chipShape,
                    color = cs.surfaceContainerHigh,
                    border = BorderStroke(LocalLinkpointLook.current.controlBorderWidth, cs.outlineVariant.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("favorites_bar_places_button"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Star,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.world_map_places),
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurface,
                            maxLines = 1,
                        )
                    }
                }

                ThemedIconButton(
                    onClick = { host.setShowFavoritesBar(false) },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("favorites_bar_collapse_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowUp,
                        contentDescription = stringResource(R.string.world_places_hide_favorites_bar_cd),
                        tint = cs.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
        }
    }
}

/**
 * Unified Places drawer providing one-tap access to Favorites (`typeDefault == 23`),
 * Landmarks (`typeDefault == 3`), recent teleport History (`recentTeleportLocations`),
 * and the grid Destinations WebView.
 *
 * When [embeddedInSheet] is true (hosted inside `WorldScreen`'s non-modal `world_docked_tool_host`),
 * renders directly via [ThemedToolPanel] with a [ThemedToolPanelCollapseButton] and zero scrim.
 * Otherwise falls back to a standalone [AccessibleModalOverlayHost] overlay for non-World tabs.
 */
@Composable
fun PlacesDrawer(
    host: ViewerHost,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    embeddedInSheet: Boolean = false,
    collapsedOverride: Boolean? = null,
    onToggleCollapsedOverride: (() -> Unit)? = null,
    onDestinationsExpandedChanged: ((Boolean) -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val sessionState by host.session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    val favorites by host.session.favoriteLandmarks.collectAsState()
    val allLandmarks by host.session.allLandmarks.collectAsState()
    val inv by host.session.inventory.collectAsState()
    val recentLocations by host.recentTeleportLocations.collectAsState()
    val teleportHistory by host.session.teleportHistory.collectAsState()
    val showFavoritesBar by host.showFavoritesBar.collectAsState()
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by host.session.rlvaRestrictions.collectAsState()
    val landmarkTeleportAllowed = remember(rlvaEnabled, rlvaRestrictions) {
        !rlvaEnabled || host.session.rlva.canTeleportLandmark()
    }
    val locationTeleportAllowed = remember(rlvaEnabled, rlvaRestrictions) {
        !rlvaEnabled || host.session.rlva.canTeleportLocation()
    }
    val canLocationTeleport = PlacesUiLogic.canExecuteLocationTeleport(
        connectionState = sessionState,
        rlvaEnabled = rlvaEnabled,
        canTeleportLocation = locationTeleportAllowed,
    )
    val activeGrid by host.activeGrid.collectAsState()
    val destinationsUrl = remember(activeGrid) {
        PlacesUiLogic.destinationsUrlForGrid(activeGrid)
    }

    val requestedTab by host.placesDrawerTab.collectAsState()
    var selectedTab by rememberSaveable { mutableStateOf(requestedTab) }
    var destinationsExpanded by rememberSaveable { mutableStateOf(false) }
    var slurlInput by rememberSaveable { mutableStateOf("") }
    var slurlError by remember { mutableStateOf<String?>(null) }
    var destinationsReloadNonce by remember { mutableIntStateOf(0) }
    var landmarkFilter by rememberSaveable { mutableStateOf("") }
    var historySearchQuery by rememberSaveable { mutableStateOf("") }
    var favoritesReorderMode by rememberSaveable { mutableStateOf(false) }
    var expandedLandmarkFolderIds by remember { mutableStateOf<Set<UUID>>(emptySet()) }
    var otherFoldersExpanded by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(true) }
    var qrLocationToShare by remember { mutableStateOf<Pair<String, String>?>(null) }
    val slurlFocusRequester = remember { FocusRequester() }
    var showCreateLandmarkDialog by remember { mutableStateOf(false) }
    var createNameInput by remember { mutableStateOf("") }
    var createDescInput by remember { mutableStateOf("") }
    var createPinToFavorites by remember { mutableStateOf(false) }
    var createTargetFolderId by remember { mutableStateOf<UUID?>(null) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var newFolderNameInput by remember { mutableStateOf("") }
    var newFolderParentId by remember { mutableStateOf<UUID?>(null) }
    var landmarkToMove by remember { mutableStateOf<Pair<InventoryItem, InventoryItem>?>(null) }
    var landmarkToEdit by remember { mutableStateOf<Pair<InventoryItem, InventoryItem>?>(null) }
    var landmarkToDelete by remember { mutableStateOf<Pair<InventoryItem, InventoryItem>?>(null) }
    var isMutatingLandmark by remember { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    LocalRecompositionObserver.current?.invoke("PlacesDrawer")
    val currentRegion by host.session.region.collectAsState()
    val currentPosition by host.session.agentPosition.collectAsState()
    val currentParcel by host.session.parcel.collectAsState()
    val resolvedLandmarks by host.session.resolvedLandmarks.collectAsState()
    val mapBlocks by host.session.mapBlocks.collectAsState()
    val mapBlocksFetchedAtMs by host.session.mapBlocksFetchedAtMs.collectAsState()
    val canSaveHere = PlacesUiLogic.canSaveLandmarkHere(isConnected, currentRegion?.name)
    val canTeleportHome = isConnected && canLocationTeleport && landmarkTeleportAllowed
    val hasTrashFolder = remember(inv) { PlacesUiLogic.hasTrashFolder(inv) }
    val landmarkTree = remember(inv) { inv.extractLandmarkFolderTree() }

    val homeSetSuccessMsg = stringResource(R.string.world_map_home_set_success)
    val homeSetFailedMsg = stringResource(R.string.world_map_home_set_failed)
    val createdMsg = stringResource(R.string.world_places_landmark_created)
    val createdPinnedMsg = stringResource(R.string.world_places_landmark_created_pinned)
    val createFailedMsg = stringResource(R.string.world_places_landmark_create_failed)
    val updatedMsg = stringResource(R.string.world_places_landmark_updated)
    val updateFailedMsg = stringResource(R.string.world_places_landmark_update_failed)
    val deletedMsg = stringResource(R.string.world_places_landmark_deleted)
    val deletedPermanentlyMsg = stringResource(R.string.world_places_landmark_deleted_permanently)
    val deleteFailedMsg = stringResource(R.string.world_places_landmark_delete_failed)
    val slurlCopiedMsg = stringResource(R.string.world_places_slurl_copied)
    val invalidSlurlMsg = stringResource(R.string.world_places_invalid_slurl)
    val pendingMsg = stringResource(R.string.world_places_landmark_pending)
    val unresolvedMsg = stringResource(R.string.world_places_landmark_unresolved)
    val readOnlyMsg = stringResource(R.string.world_places_landmark_readonly)
    val otherFoldersLabel = stringResource(R.string.world_places_folder_other)

    fun openCreateLandmarkDialog(
        pinDefault: Boolean,
        prefillName: String? = null,
        prefillDescription: String? = null,
    ) {
        if (prefillName != null) {
            createNameInput = prefillName.take(PlacesUiLogic.MAX_LANDMARK_NAME_LENGTH)
            createDescInput = prefillDescription.orEmpty().take(PlacesUiLogic.MAX_LANDMARK_DESCRIPTION_LENGTH)
        } else {
            val regionName = currentRegion?.name?.takeIf { it.isNotBlank() } ?: return
            val currentPos = host.session.agentPosition.value
            val sx = currentPos?.x?.toInt() ?: 128
            val sy = currentPos?.y?.toInt() ?: 128
            val sz = currentPos?.z?.toInt() ?: 30
            createNameInput = PlacesUiLogic.defaultLandmarkName(
                regionName = regionName,
                parcelName = currentParcel?.name,
                x = sx,
                y = sy,
                z = sz,
            )
            createDescInput = ""
        }
        createPinToFavorites = pinDefault
        createTargetFolderId = landmarkTree.rootFolderId ?: landmarkTree.destinationFolders.firstOrNull()?.folderId
        showCreateLandmarkDialog = true
    }

    fun requestMoveLandmark(item: InventoryItem) {
        if (!PlacesUiLogic.canMutateLandmark(item, inv)) {
            statusIsError = true
            statusMessage = readOnlyMsg
            return
        }
        val target = PlacesUiLogic.resolveEditableLandmarkTarget(item, inv)
        landmarkToMove = item to target
    }

    fun copyHistorySlurl(entry: TeleportHistoryEntry) {
        val sx = entry.x.toInt()
        val sy = entry.y.toInt()
        val sz = entry.z.toInt()
        val slurl = PairingPayloadCodec.encodeSlurl(
            regionName = entry.regionName,
            x = sx,
            y = sy,
            z = sz,
        )
        if (slurl == null) {
            statusIsError = true
            statusMessage = unresolvedMsg
            return
        }
        scope.launch {
            clipboard.setClipEntry(ClipData.newPlainText(entry.regionName, slurl).toClipEntry())
        }
        statusIsError = false
        statusMessage = slurlCopiedMsg
    }

    suspend fun resolveLandmarkLocation(item: InventoryItem): ResolvedLandmarkDestination? = PlacesUiLogic.resolveLandmarkDestination(
        item = item,
        inv = inv,
        resolvedLandmarks = resolvedLandmarks,
        mapBlocks = mapBlocks,
        currentRegion = currentRegion,
        fetchLandmarkAsset = host.session::fetchLandmarkAsset,
    )

    fun copyLandmarkSlurl(item: InventoryItem) {
        val target = PlacesUiLogic.resolveEditableLandmarkTarget(item, inv)
        val cached = resolvedLandmarks[item.id] ?: resolvedLandmarks[target.id]
        val immediate = PlacesUiLogic.formatLandmarkSlurl(cached, fallbackItem = null)
        if (immediate != null) {
            scope.launch {
                clipboard.setClipEntry(
                    ClipData.newPlainText("SLurl", immediate.second).toClipEntry(),
                )
            }
            statusIsError = false
            statusMessage = slurlCopiedMsg
            return
        }
        scope.launch {
            val resolved = resolveLandmarkLocation(item)
            if (resolved != null) {
                clipboard.setClipEntry(
                    ClipData.newPlainText("SLurl", resolved.slurl).toClipEntry(),
                )
                statusIsError = false
                statusMessage = slurlCopiedMsg
            } else {
                statusIsError = true
                statusMessage = if (PlacesUiLogic.isPendingResolution(cached)) pendingMsg else unresolvedMsg
            }
        }
    }

    fun shareLandmarkSlurl(item: InventoryItem) {
        val target = PlacesUiLogic.resolveEditableLandmarkTarget(item, inv)
        val cached = resolvedLandmarks[item.id] ?: resolvedLandmarks[target.id]
        val immediate = PlacesUiLogic.formatLandmarkSlurl(cached, fallbackItem = null)
        if (immediate != null) {
            statusMessage = null
            qrLocationToShare = immediate
            return
        }
        scope.launch {
            val resolved = resolveLandmarkLocation(item)
            if (resolved != null) {
                statusMessage = null
                qrLocationToShare = resolved.destination.toDisplayLabel() to resolved.slurl
            } else {
                statusIsError = true
                statusMessage = if (PlacesUiLogic.isPendingResolution(cached)) pendingMsg else unresolvedMsg
            }
        }
    }

    fun previewLandmarkOnMap(item: InventoryItem) {
        val target = PlacesUiLogic.resolveEditableLandmarkTarget(item, inv)
        val cached = resolvedLandmarks[item.id] ?: resolvedLandmarks[target.id]
        val cachedRegion = cached?.regionName?.takeIf { it.isNotBlank() }
        if (cachedRegion != null) {
            statusMessage = null
            host.previewRegionOnMap(cachedRegion)
            return
        }
        scope.launch {
            val resolved = resolveLandmarkLocation(item)
            if (resolved != null) {
                statusMessage = null
                host.previewRegionOnMap(resolved.destination.region)
            } else {
                statusIsError = true
                statusMessage = if (PlacesUiLogic.isPendingResolution(cached)) pendingMsg else unresolvedMsg
            }
        }
    }

    fun requestEditLandmark(item: InventoryItem) {
        if (!PlacesUiLogic.canMutateLandmark(item, inv)) {
            statusIsError = true
            statusMessage = readOnlyMsg
            return
        }
        val target = PlacesUiLogic.resolveEditableLandmarkTarget(item, inv)
        landmarkToEdit = item to target
    }

    fun requestDeleteLandmark(item: InventoryItem) {
        if (!PlacesUiLogic.canMutateLandmark(item, inv)) {
            statusIsError = true
            statusMessage = readOnlyMsg
            return
        }
        val target = PlacesUiLogic.resolveEditableLandmarkTarget(item, inv)
        landmarkToDelete = item to target
    }

    val effectiveTab = PlacesUiLogic.resolveSelectedTab(selectedTab, destinationsUrl)
    val isFullWidth = effectiveTab == PlacesTab.DESTINATIONS && destinationsExpanded
    val currentOnDestinationsExpandedChanged by rememberUpdatedState(onDestinationsExpandedChanged)
    LaunchedEffect(isFullWidth) {
        currentOnDestinationsExpandedChanged?.invoke(isFullWidth)
    }
    DisposableEffect(Unit) {
        onDispose {
            currentOnDestinationsExpandedChanged?.invoke(false)
        }
    }
    var localCollapsed by rememberSaveable { mutableStateOf(false) }
    val collapsed = collapsedOverride ?: localCollapsed
    val toggleCollapsed: () -> Unit = {
        if (onToggleCollapsedOverride != null) {
            onToggleCollapsedOverride()
        } else {
            localCollapsed = !localCollapsed
        }
    }
    LaunchedEffect(requestedTab) {
        selectedTab = requestedTab
    }

    LaunchedEffect(isConnected) {
        if (isConnected) {
            statusMessage = null
            val _ = runConnectedSessionAction(host.session) {
                host.session.loadPlacesFolders()
                host.session.resolveLandmarksForMap()
            }
        }
    }

    LaunchedEffect(isConnected, favorites.size, allLandmarks.size) {
        if (isConnected && (favorites.isNotEmpty() || allLandmarks.isNotEmpty())) {
            val _ = runConnectedSessionAction(host.session) {
                host.session.resolveLandmarksForMap()
            }
        }
    }

    val filteredLandmarks = remember(allLandmarks, landmarkFilter) {
        PlacesUiLogic.filterLandmarks(allLandmarks, landmarkFilter)
    }
    val flattenedLandmarkRows = remember(landmarkTree, expandedLandmarkFolderIds, otherFoldersExpanded) {
        PlacesUiLogic.flattenLandmarkTreeForDisplay(
            tree = landmarkTree,
            expandedFolderIds = expandedLandmarkFolderIds,
            otherExpanded = otherFoldersExpanded,
        )
    }
    val filteredHistory = remember(recentLocations, historySearchQuery) {
        PlacesUiLogic.filterHistory(recentLocations, historySearchQuery)
    }
    val historySections = remember(filteredHistory) {
        PlacesUiLogic.groupHistoryByDate(filteredHistory)
    }

    val density = LocalDensity.current
    val windowHeightDp = with(density) { LocalWindowInfo.current.containerSize.height.toDp() }
    val isCompactHeight = windowHeightDp > 0.dp && windowHeightDp <= 480.dp

    val placesTitle = stringResource(R.string.world_map_places)
    val placesPanelContent: @Composable (
        onCloseAction: () -> Unit,
        panelModifier: Modifier,
        showCollapseToggle: Boolean,
        panelFillHeight: Boolean,
    ) -> Unit = { onCloseAction, panelModifier, showCollapseToggle, panelFillHeight ->
        ThemedToolPanel(
            title = placesTitle,
            subtitle = "${favorites.size} ${stringResource(R.string.world_places_tab_favorites)} · ${allLandmarks.size} ${stringResource(R.string.world_places_tab_landmarks)}",
            accentColor = cs.primary,
            onClose = onCloseAction,
            closeTestTag = "places_drawer_close",
            closeContentDescription = stringResource(R.string.world_places_close_cd),
            playCloseSound = false,
            showBody = if (showCollapseToggle) !collapsed else true,
            headerActions = {
                PlacesPanelHeaderActions(
                    currentRegion = currentRegion,
                    canSaveHere = canSaveHere,
                    isConnected = isConnected,
                    showCollapseToggle = showCollapseToggle,
                    collapsed = collapsed,
                    onCreateLandmarkHere = {
                        openCreateLandmarkDialog(pinDefault = selectedTab == PlacesTab.FAVORITES)
                    },
                    onShareCurrentQr = { regionName ->
                        val currentPos = host.session.agentPosition.value
                        val sx = currentPos?.x?.toInt() ?: 128
                        val sy = currentPos?.y?.toInt() ?: 128
                        val sz = currentPos?.z?.toInt() ?: 30
                        val slurl = PairingPayloadCodec.encodeSlurl(regionName, sx, sy, sz)
                        if (slurl != null) {
                            qrLocationToShare = "$regionName ($sx, $sy, $sz)" to slurl
                        }
                    },
                    onToggleCollapsed = toggleCollapsed,
                )
            },
            scrollableBody = false,
            embeddedInSheet = true,
            fillHeight = panelFillHeight,
            bodyPaddingOverride = if (isCompactHeight) PaddingValues(horizontal = 12.dp, vertical = 4.dp) else null,
            bodySpacingOverride = if (isCompactHeight) 2.dp else null,
            modifier = panelModifier,
        ) {
            if (!isConnected) {
                SimulatorReconnectingBanner(testTag = "places_reconnecting_banner")
                Spacer(Modifier.height(if (isCompactHeight) 2.dp else 6.dp))
            }
            statusMessage?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (statusIsError) cs.error else cs.primary,
                    modifier = Modifier
                        .padding(bottom = if (isCompactHeight) 2.dp else 6.dp)
                        .testTag("places_status_message"),
                )
            }

            PlacesHomeActionsBar(
                currentRegion = currentRegion,
                currentPosition = currentPosition,
                canTeleportHome = canTeleportHome,
                canSetHome = canSaveHere,
                onTeleportHome = {
                    if (canTeleportHome && runConnectedSessionAction(
                            host.session,
                            disconnectedMsg,
                            {
                                statusIsError = true
                                statusMessage = it
                            },
                        ) {
                            host.session.teleportHome()
                        }
                    ) {
                        onDismiss()
                    }
                },
                onSetHome = {
                    var ok = false
                    if (runConnectedSessionAction(
                            host.session,
                            disconnectedMsg,
                            {
                                statusIsError = true
                                statusMessage = it
                            },
                        ) {
                            ok = host.session.setHomeHere()
                        }
                    ) {
                        statusIsError = !ok
                        statusMessage = if (ok) homeSetSuccessMsg else homeSetFailedMsg
                    }
                },
            )

            // Quick-teleport SLURL / Region/x/y/z bar with compact inline history navigation
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (teleportHistory.canGoBack || teleportHistory.canGoForward) {
                    ThemedIconButton(
                        onClick = {
                            if (canLocationTeleport && runConnectedSessionAction(
                                    host.session,
                                    disconnectedMsg,
                                    {
                                        statusIsError = true
                                        statusMessage = it
                                    },
                                ) {
                                    host.session.teleportBack()
                                }
                            ) {
                                onDismiss()
                            }
                        },
                        enabled = canLocationTeleport && teleportHistory.canGoBack,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("places_tp_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.shell_root_tp_back),
                        )
                    }
                    ThemedIconButton(
                        onClick = {
                            if (canLocationTeleport && runConnectedSessionAction(
                                    host.session,
                                    disconnectedMsg,
                                    {
                                        statusIsError = true
                                        statusMessage = it
                                    },
                                ) {
                                    host.session.teleportForward()
                                }
                            ) {
                                onDismiss()
                            }
                        },
                        enabled = canLocationTeleport && teleportHistory.canGoForward,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("places_tp_forward_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = stringResource(R.string.shell_root_tp_forward),
                        )
                    }
                }
                ThemedTextField(
                    value = slurlInput,
                    onValueChange = {
                        slurlInput = it
                        slurlError = null
                        statusMessage = null
                    },
                    label = { Text(stringResource(R.string.dest_teleport_slurl_label)) },
                    isError = slurlError != null,
                    errorMessage = slurlError,
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(slurlFocusRequester)
                        .worldTextInputFocus(host.worldInput)
                        .testTag("places_slurl_input"),
                )
                ThemedButton(
                    enabled = canLocationTeleport && slurlInput.isNotBlank(),
                    onClick = {
                        val target = PlacesUiLogic.parseQuickTeleportInput(slurlInput)
                        if (target != null && canLocationTeleport) {
                            slurlError = null
                            statusMessage = null
                            scope.launch {
                                if (runConnectedSessionAction(
                                        host.session,
                                        disconnectedMsg,
                                        {
                                            statusIsError = true
                                            statusMessage = it
                                        },
                                    ) {
                                        host.session.teleport(
                                            target.region,
                                            target.x,
                                            target.y,
                                            target.z,
                                        )
                                    }
                                ) {
                                    onDismiss()
                                }
                            }
                        } else if (target == null) {
                            slurlError = invalidSlurlMsg
                            statusIsError = true
                            statusMessage = null
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("places_slurl_go_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Explore,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.dest_teleport_go),
                        maxLines = 1,
                    )
                }
            }

            Spacer(Modifier.height(if (isCompactHeight) 2.dp else 6.dp))

            // Horizontally scrollable tab selector (48.dp minimum touch target, unclipped labels)
            PlacesTabStrip(
                effectiveTab = effectiveTab,
                onSelectTab = { tab ->
                    selectedTab = tab
                    host.placesDrawerTab.value = tab
                },
            )

            Spacer(Modifier.height(if (isCompactHeight) 4.dp else 10.dp))
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
            Spacer(Modifier.height(if (isCompactHeight) 4.dp else 8.dp))

            when (effectiveTab) {
                PlacesTab.FAVORITES -> {
                    PlacesFavoritesTabContent(
                        host = host,
                        inv = inv,
                        favorites = favorites,
                        resolvedLandmarks = resolvedLandmarks,
                        mapBlocks = mapBlocks,
                        mapBlocksFetchedAtMs = mapBlocksFetchedAtMs,
                        showFavoritesBar = showFavoritesBar,
                        favoritesReorderMode = favoritesReorderMode,
                        onFavoritesReorderModeChange = { favoritesReorderMode = it },
                        isConnected = isConnected,
                        landmarkTeleportAllowed = landmarkTeleportAllowed,
                        isMutatingLandmark = isMutatingLandmark,
                        hasDestinationFolders = landmarkTree.destinationFolders.isNotEmpty(),
                        disconnectedMsg = disconnectedMsg,
                        onStatusError = { msg ->
                            statusIsError = true
                            statusMessage = msg
                        },
                        onDismiss = onDismiss,
                        onCopySlurl = ::copyLandmarkSlurl,
                        onShareSlurl = ::shareLandmarkSlurl,
                        onPreviewOnMap = ::previewLandmarkOnMap,
                        onEdit = ::requestEditLandmark,
                        onMove = ::requestMoveLandmark,
                        onDelete = ::requestDeleteLandmark,
                    )
                }

                PlacesTab.LANDMARKS -> {
                    PlacesLandmarksTabContent(
                        host = host,
                        inv = inv,
                        favorites = favorites,
                        resolvedLandmarks = resolvedLandmarks,
                        mapBlocks = mapBlocks,
                        mapBlocksFetchedAtMs = mapBlocksFetchedAtMs,
                        landmarkTree = landmarkTree,
                        landmarkFilter = landmarkFilter,
                        onLandmarkFilterChange = { landmarkFilter = it },
                        filteredLandmarks = filteredLandmarks,
                        flattenedLandmarkRows = flattenedLandmarkRows,
                        expandedLandmarkFolderIds = expandedLandmarkFolderIds,
                        onExpandedLandmarkFolderIdsChange = { expandedLandmarkFolderIds = it },
                        otherFoldersExpanded = otherFoldersExpanded,
                        onOtherFoldersExpandedChange = { otherFoldersExpanded = it },
                        otherFoldersLabel = otherFoldersLabel,
                        isConnected = isConnected,
                        landmarkTeleportAllowed = landmarkTeleportAllowed,
                        isMutatingLandmark = isMutatingLandmark,
                        disconnectedMsg = disconnectedMsg,
                        onStatusError = { msg ->
                            statusIsError = true
                            statusMessage = msg
                        },
                        onRequestNewFolder = {
                            newFolderNameInput = ""
                            newFolderParentId = landmarkTree.rootFolderId
                            showCreateFolderDialog = true
                        },
                        onRequestReorderFavorites = {
                            favoritesReorderMode = true
                            selectedTab = PlacesTab.FAVORITES
                            host.placesDrawerTab.value = PlacesTab.FAVORITES
                        },
                        onDismiss = onDismiss,
                        onCopySlurl = ::copyLandmarkSlurl,
                        onShareSlurl = ::shareLandmarkSlurl,
                        onPreviewOnMap = ::previewLandmarkOnMap,
                        onEdit = ::requestEditLandmark,
                        onMove = ::requestMoveLandmark,
                        onDelete = ::requestDeleteLandmark,
                    )
                }

                PlacesTab.HISTORY -> {
                    PlacesHistoryTabContent(
                        host = host,
                        recentLocations = recentLocations,
                        mapBlocks = mapBlocks,
                        mapBlocksFetchedAtMs = mapBlocksFetchedAtMs,
                        historySearchQuery = historySearchQuery,
                        onHistorySearchQueryChange = { historySearchQuery = it },
                        historySections = historySections,
                        canLocationTeleport = canLocationTeleport,
                        canSaveHere = canSaveHere,
                        onDismiss = onDismiss,
                        onCopyHistorySlurl = ::copyHistorySlurl,
                        onSaveHistoryAsLandmark = { entry ->
                            val sx = entry.x.toInt()
                            val sy = entry.y.toInt()
                            val sz = entry.z.toInt()
                            val label = "${entry.regionName} ($sx, $sy, $sz)"
                            openCreateLandmarkDialog(
                                pinDefault = false,
                                prefillName = label,
                                prefillDescription = label,
                            )
                        },
                        onShareHistoryQr = { label, slurl ->
                            qrLocationToShare = label to slurl
                        },
                    )
                }

                PlacesTab.DESTINATIONS -> {
                    PlacesDestinationsTabContent(
                        host = host,
                        activeGrid = activeGrid,
                        destinationsUrl = destinationsUrl,
                        destinationsExpanded = destinationsExpanded,
                        onToggleDestinationsExpanded = { destinationsExpanded = !destinationsExpanded },
                        destinationsReloadNonce = destinationsReloadNonce,
                        onReloadDestinations = { destinationsReloadNonce++ },
                        slurlFocusRequester = slurlFocusRequester,
                        onDismiss = onDismiss,
                    )
                }
            }
        }
    }

    if (embeddedInSheet) {
        PlacesDrawerEmbeddedPanel(modifier = modifier) { embeddedModifier ->
            placesPanelContent(
                onDismiss,
                embeddedModifier,
                true,
                !collapsed,
            )
        }
    } else {
        PlacesDrawerModalOverlay(
            placesTitle = placesTitle,
            isFullWidth = isFullWidth,
            onDismiss = onDismiss,
            modifier = modifier,
        ) { dismissOverlay ->
            placesPanelContent(
                dismissOverlay,
                Modifier.fillMaxSize(),
                false,
                true,
            )
        }
    }

    if (showCreateLandmarkDialog) {
        PlacesCreateLandmarkDialog(
            host = host,
            landmarkTree = landmarkTree,
            isConnected = isConnected,
            createNameInput = createNameInput,
            onCreateNameChange = { createNameInput = it },
            createDescInput = createDescInput,
            onCreateDescChange = { createDescInput = it },
            createPinToFavorites = createPinToFavorites,
            onCreatePinChange = { createPinToFavorites = it },
            createTargetFolderId = createTargetFolderId,
            onCreateTargetFolderChange = { createTargetFolderId = it },
            disconnectedMsg = disconnectedMsg,
            createdMsg = createdMsg,
            createdPinnedMsg = createdPinnedMsg,
            createFailedMsg = createFailedMsg,
            onDismiss = { showCreateLandmarkDialog = false },
            onFolderExpanded = { folderId ->
                expandedLandmarkFolderIds = expandedLandmarkFolderIds + folderId
            },
            onStatus = { isError, msg ->
                statusIsError = isError
                statusMessage = msg
            },
        )
    }

    if (showCreateFolderDialog) {
        PlacesCreateFolderDialog(
            host = host,
            landmarkTree = landmarkTree,
            isConnected = isConnected,
            newFolderNameInput = newFolderNameInput,
            onNewFolderNameChange = { newFolderNameInput = it },
            newFolderParentId = newFolderParentId,
            onNewFolderParentChange = { newFolderParentId = it },
            disconnectedMsg = disconnectedMsg,
            onDismiss = { showCreateFolderDialog = false },
            onFolderExpanded = { folderId ->
                expandedLandmarkFolderIds = expandedLandmarkFolderIds + folderId
            },
            onStatus = { isError, msg ->
                statusIsError = isError
                statusMessage = msg
            },
        )
    }

    landmarkToMove?.let { (_, targetItem) ->
        PlacesMoveLandmarkDialog(
            host = host,
            targetItem = targetItem,
            landmarkTree = landmarkTree,
            isConnected = isConnected,
            disconnectedMsg = disconnectedMsg,
            onDismiss = { landmarkToMove = null },
            onFolderExpanded = { folderId ->
                expandedLandmarkFolderIds = expandedLandmarkFolderIds + folderId
            },
            onStatus = { isError, msg ->
                statusIsError = isError
                statusMessage = msg
            },
        )
    }

    landmarkToEdit?.let { (displayItem, targetItem) ->
        EditLandmarkDialog(
            initialName = targetItem.name,
            initialDescription = targetItem.description,
            enabled = isConnected && !isMutatingLandmark,
            nameInputModifier = Modifier.worldTextInputFocus(host.worldInput),
            descriptionInputModifier = Modifier.worldTextInputFocus(host.worldInput),
            onDismiss = { landmarkToEdit = null },
            onSave = { newName, newDescription ->
                val cleanName = PlacesUiLogic.sanitizeLandmarkName(newName)
                val cleanDesc = PlacesUiLogic.sanitizeLandmarkDescription(newDescription)
                if (cleanName.isEmpty()) return@EditLandmarkDialog
                val _ = runConnectedSessionAction(
                    session = host.session,
                    disconnectedMessage = disconnectedMsg,
                    onDisconnected = { msg ->
                        statusIsError = true
                        statusMessage = msg
                    },
                ) {
                    isMutatingLandmark = true
                    landmarkToEdit = null
                    scope.launch {
                        try {
                            if (cleanDesc == targetItem.description) {
                                host.session.renameInventoryItemAsync(targetItem.id, cleanName)
                            } else {
                                val _ = host.session.updateInventoryItemPropertiesAsync(
                                    itemId = targetItem.id,
                                    update = InventoryItemPropertiesUpdate(
                                        name = cleanName,
                                        description = cleanDesc,
                                    ),
                                )
                            }
                            if (displayItem.id != targetItem.id && cleanName != displayItem.name) {
                                try {
                                    host.session.renameInventoryItemAsync(displayItem.id, cleanName)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    // Link rename is best-effort after target update succeeds.
                                }
                            }
                            statusIsError = false
                            statusMessage = updatedMsg
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            statusIsError = true
                            statusMessage = e.message?.takeIf { it.isNotBlank() } ?: updateFailedMsg
                        } finally {
                            isMutatingLandmark = false
                        }
                    }
                }
            },
        )
    }

    landmarkToDelete?.let { (displayItem, targetItem) ->
        ConfirmDestructiveDialog(
            title = stringResource(R.string.world_places_delete_landmark_title),
            message = if (hasTrashFolder) {
                stringResource(R.string.world_places_delete_landmark_message, targetItem.name)
            } else {
                stringResource(R.string.world_places_delete_landmark_permanent_message, targetItem.name)
            },
            confirmLabel = stringResource(R.string.world_places_action_delete),
            confirmTestTag = "places_delete_landmark_confirm",
            dismissTestTag = "places_delete_landmark_dismiss",
            onDismiss = { landmarkToDelete = null },
            onConfirm = {
                val _ = runConnectedSessionAction(
                    session = host.session,
                    disconnectedMessage = disconnectedMsg,
                    onDisconnected = { msg ->
                        statusIsError = true
                        statusMessage = msg
                    },
                ) {
                    isMutatingLandmark = true
                    landmarkToDelete = null
                    scope.launch {
                        try {
                            val useTrash = host.session.trashFolderId() != null
                            if (useTrash) {
                                host.session.trashInventoryItemAsync(targetItem.id)
                            } else {
                                host.session.removeInventoryItemAsync(targetItem.id)
                            }
                            if (displayItem.id != targetItem.id) {
                                try {
                                    host.session.unpinLandmarkFromFavorites(displayItem.id)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    // Best-effort cleanup of the Favorites link after deleting target.
                                }
                            }
                            statusIsError = false
                            statusMessage = if (useTrash) deletedMsg else deletedPermanentlyMsg
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            statusIsError = true
                            statusMessage = e.message?.takeIf { it.isNotBlank() } ?: deleteFailedMsg
                        } finally {
                            isMutatingLandmark = false
                        }
                    }
                }
            },
        )
    }

    qrLocationToShare?.let { (displayLabel, slurl) ->
        QrPairingSheet(
            title = stringResource(R.string.qr_sheet_title_slurl),
            qrPayload = slurl,
            summaryRows = listOf(
                QrSummaryRow(stringResource(R.string.qr_summary_destination), displayLabel),
                QrSummaryRow(stringResource(R.string.qr_summary_slurl), slurl),
            ),
            isSensitive = false,
            copyActionLabel = stringResource(R.string.qr_copy_slurl),
            onCopyClick = {
                scope.launch {
                    clipboard.setClipEntry(
                        ClipData.newPlainText("SLurl", slurl).toClipEntry(),
                    )
                }
            },
            onDismiss = { qrLocationToShare = null },
        )
    }
}

@Composable
private fun ColumnScope.PlacesFavoritesTabContent(
    host: ViewerHost,
    inv: InventoryState,
    favorites: List<InventoryItem>,
    resolvedLandmarks: Map<UUID, ResolvedLandmark>,
    mapBlocks: Map<Pair<Int, Int>, MapBlockInfo>,
    mapBlocksFetchedAtMs: Long,
    showFavoritesBar: Boolean,
    favoritesReorderMode: Boolean,
    onFavoritesReorderModeChange: (Boolean) -> Unit,
    isConnected: Boolean,
    landmarkTeleportAllowed: Boolean,
    isMutatingLandmark: Boolean,
    hasDestinationFolders: Boolean,
    disconnectedMsg: String,
    onStatusError: (String) -> Unit,
    onDismiss: () -> Unit,
    onCopySlurl: (InventoryItem) -> Unit,
    onShareSlurl: (InventoryItem) -> Unit,
    onPreviewOnMap: (InventoryItem) -> Unit,
    onEdit: (InventoryItem) -> Unit,
    onMove: (InventoryItem) -> Unit,
    onDelete: (InventoryItem) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(modifier = Modifier.weight(1f)) {
            ThemedSwitchRow(
                title = stringResource(R.string.world_places_favorites_bar_toggle),
                checked = showFavoritesBar,
                onCheckedChange = { host.setShowFavoritesBar(it) },
                modifier = Modifier.testTag("places_favorites_bar_switch"),
            )
        }
        if (favorites.size > 1 || favoritesReorderMode) {
            ThemedButton(
                onClick = { onFavoritesReorderModeChange(!favoritesReorderMode) },
                checked = favoritesReorderMode,
                variant = if (favoritesReorderMode) {
                    ThemedButtonVariant.PRIMARY
                } else {
                    ThemedButtonVariant.OUTLINED
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("places_favorites_reorder_toggle"),
            ) {
                Icon(
                    imageVector = Icons.Filled.SwapVert,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = stringResource(
                        if (favoritesReorderMode) {
                            R.string.world_places_favorites_done
                        } else {
                            R.string.world_places_favorites_reorder
                        },
                    ),
                    maxLines = 1,
                )
            }
        }
    }
    Spacer(Modifier.height(6.dp))
    if (favorites.isEmpty()) {
        LinkpointStateBlock(
            message = stringResource(R.string.world_places_empty_favorites),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag("places_favorites_empty_state"),
        )
    } else {
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(favorites.size, key = { idx -> favorites[idx].id }) { idx ->
                val item = favorites[idx]
                val assetId = remember(item, inv) {
                    inv.resolveItem(item).assetId ?: item.assetId
                }
                val canMutate = remember(item, inv) {
                    PlacesUiLogic.canMutateLandmark(item, inv)
                }
                val resolvedDestination = remember(item, inv, resolvedLandmarks) {
                    PlacesUiLogic.resolveCachedLandmarkDestination(
                        item = item,
                        inv = inv,
                        resolvedLandmarks = resolvedLandmarks,
                    )
                }
                PlacesLandmarkRow(
                    item = item,
                    isPinned = true,
                    canTeleport = isConnected && landmarkTeleportAllowed && assetId != null,
                    canTogglePin = isConnected,
                    canEdit = isConnected && canMutate && !isMutatingLandmark,
                    canDelete = isConnected && canMutate && !isMutatingLandmark,
                    canMove = isConnected && canMutate && !isMutatingLandmark && hasDestinationFolders,
                    resolvedDestination = resolvedDestination,
                    regionHealth = placesLandmarkRegionHealth(item, inv, resolvedLandmarks, mapBlocks, mapBlocksFetchedAtMs),
                    reorderMode = favoritesReorderMode,
                    canMoveUp = idx > 0,
                    canMoveDown = idx < favorites.lastIndex,
                    onMoveUp = {
                        val _ = host.moveFavoriteLandmark(item.id, -1)
                    },
                    onMoveDown = {
                        val _ = host.moveFavoriteLandmark(item.id, +1)
                    },
                    onTeleport = {
                        if (assetId != null) {
                            if (runConnectedSessionAction(
                                    host.session,
                                    disconnectedMsg,
                                    onStatusError,
                                ) {
                                    host.session.teleportToLandmark(assetId, item.name)
                                }
                            ) {
                                onDismiss()
                            }
                        }
                    },
                    onTogglePin = {
                        val _ = runConnectedSessionAction(
                            host.session,
                            disconnectedMsg,
                            onStatusError,
                        ) {
                            host.session.unpinLandmarkFromFavorites(item.id)
                        }
                    },
                    onCopySlurl = { onCopySlurl(item) },
                    onShareSlurl = { onShareSlurl(item) },
                    onPreviewOnMap = { onPreviewOnMap(item) },
                    onEdit = { onEdit(item) },
                    onMove = { onMove(item) },
                    onDelete = { onDelete(item) },
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.PlacesLandmarksTabContent(
    host: ViewerHost,
    inv: InventoryState,
    favorites: List<InventoryItem>,
    resolvedLandmarks: Map<UUID, ResolvedLandmark>,
    mapBlocks: Map<Pair<Int, Int>, MapBlockInfo>,
    mapBlocksFetchedAtMs: Long,
    landmarkTree: LandmarkFolderTree,
    landmarkFilter: String,
    onLandmarkFilterChange: (String) -> Unit,
    filteredLandmarks: List<InventoryItem>,
    flattenedLandmarkRows: List<LandmarkTreeDisplayRow>,
    expandedLandmarkFolderIds: Set<UUID>,
    onExpandedLandmarkFolderIdsChange: (Set<UUID>) -> Unit,
    otherFoldersExpanded: Boolean,
    onOtherFoldersExpandedChange: (Boolean) -> Unit,
    otherFoldersLabel: String,
    isConnected: Boolean,
    landmarkTeleportAllowed: Boolean,
    isMutatingLandmark: Boolean,
    disconnectedMsg: String,
    onStatusError: (String) -> Unit,
    onRequestNewFolder: () -> Unit,
    onRequestReorderFavorites: () -> Unit,
    onDismiss: () -> Unit,
    onCopySlurl: (InventoryItem) -> Unit,
    onShareSlurl: (InventoryItem) -> Unit,
    onPreviewOnMap: (InventoryItem) -> Unit,
    onEdit: (InventoryItem) -> Unit,
    onMove: (InventoryItem) -> Unit,
    onDelete: (InventoryItem) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemedTextField(
            value = landmarkFilter,
            onValueChange = onLandmarkFilterChange,
            modifier = Modifier
                .weight(1f)
                .worldTextInputFocus(host.worldInput)
                .testTag("places_landmarks_filter"),
            label = { Text(stringResource(R.string.world_places_filter_landmarks)) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            },
            trailingIcon = {
                if (landmarkFilter.isNotEmpty()) {
                    ThemedIconButton(
                        onClick = { onLandmarkFilterChange("") },
                        modifier = Modifier
                            .defaultMinSize(
                                minWidth = StatePrimitivesDefaults.MIN_CTA_TOUCH_TARGET,
                                minHeight = StatePrimitivesDefaults.MIN_CTA_TOUCH_TARGET,
                            )
                            .testTag("places_landmarks_filter_clear"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Clear,
                            contentDescription = stringResource(R.string.world_places_clear_landmark_filter_cd),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            },
            singleLine = true,
        )
        ThemedButton(
            enabled = isConnected && landmarkTree.rootFolderId != null,
            variant = ThemedButtonVariant.OUTLINED,
            onClick = onRequestNewFolder,
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("places_new_folder_button"),
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = stringResource(R.string.world_places_create_folder_button),
                maxLines = 1,
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    val isSearchingLandmarks = landmarkFilter.isNotBlank()
    if (isSearchingLandmarks) {
        if (filteredLandmarks.isEmpty()) {
            LinkpointStateBlock(
                message = stringResource(R.string.world_places_landmarks_empty_filter),
                actionLabel = stringResource(R.string.world_places_clear_filter),
                onAction = { onLandmarkFilterChange("") },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("places_landmarks_empty_state"),
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(filteredLandmarks, key = { it.id }) { item ->
                    val assetId = remember(item, inv) {
                        inv.resolveItem(item).assetId ?: item.assetId
                    }
                    val pinned = remember(item, favorites, inv) {
                        PlacesUiLogic.isLandmarkPinned(item, favorites, inv)
                    }
                    val canMutate = remember(item, inv) {
                        PlacesUiLogic.canMutateLandmark(item, inv)
                    }
                    val resolvedDestination = remember(item, inv, resolvedLandmarks) {
                        PlacesUiLogic.resolveCachedLandmarkDestination(
                            item = item,
                            inv = inv,
                            resolvedLandmarks = resolvedLandmarks,
                        )
                    }
                    PlacesLandmarkRow(
                        item = item,
                        isPinned = pinned,
                        canTeleport = isConnected && landmarkTeleportAllowed && assetId != null,
                        canTogglePin = isConnected,
                        canEdit = isConnected && canMutate && !isMutatingLandmark,
                        canDelete = isConnected && canMutate && !isMutatingLandmark,
                        canMove = isConnected && canMutate && !isMutatingLandmark && landmarkTree.destinationFolders.isNotEmpty(),
                        folderPathLabel = landmarkTree.folderPathByItemId[item.id],
                        resolvedDestination = resolvedDestination,
                        regionHealth = placesLandmarkRegionHealth(item, inv, resolvedLandmarks, mapBlocks, mapBlocksFetchedAtMs),
                        onTeleport = {
                            if (assetId != null) {
                                if (runConnectedSessionAction(
                                        host.session,
                                        disconnectedMsg,
                                        onStatusError,
                                    ) {
                                        host.session.teleportToLandmark(assetId, item.name)
                                    }
                                ) {
                                    onDismiss()
                                }
                            }
                        },
                        onTogglePin = {
                            val _ = runConnectedSessionAction(
                                host.session,
                                disconnectedMsg,
                                onStatusError,
                            ) {
                                if (pinned) {
                                    host.session.unpinLandmarkFromFavorites(item.id)
                                } else {
                                    host.session.pinLandmarkToFavorites(item.id)
                                }
                            }
                        },
                        onCopySlurl = { onCopySlurl(item) },
                        onShareSlurl = { onShareSlurl(item) },
                        onPreviewOnMap = { onPreviewOnMap(item) },
                        onEdit = { onEdit(item) },
                        onMove = { onMove(item) },
                        onDelete = { onDelete(item) },
                    )
                }
            }
        }
    } else if (landmarkTree.isEmpty) {
        LinkpointStateBlock(
            message = stringResource(R.string.world_places_empty_landmarks),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag("places_landmarks_empty_state"),
        )
    } else {
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(flattenedLandmarkRows, key = { it.stableKey }) { row ->
                when (row) {
                    is LandmarkTreeDisplayRow.FolderRow -> {
                        val node = row.node
                        val displayName = if (node.isVirtualOther) otherFoldersLabel else node.name
                        PlacesLandmarkFolderRow(
                            name = displayName,
                            landmarkCount = node.totalLandmarkCount,
                            expanded = row.expanded,
                            indentLevel = node.depth,
                            testTag = if (node.folderId != null) {
                                "places_landmark_folder_${node.folderId}"
                            } else {
                                "places_landmark_folder_other"
                            },
                            onToggle = {
                                val folderId = node.folderId
                                if (folderId == null) {
                                    onOtherFoldersExpandedChange(!otherFoldersExpanded)
                                } else if (folderId in expandedLandmarkFolderIds) {
                                    onExpandedLandmarkFolderIdsChange(expandedLandmarkFolderIds - folderId)
                                } else {
                                    onExpandedLandmarkFolderIdsChange(expandedLandmarkFolderIds + folderId)
                                    if (!node.isLoaded && isConnected) {
                                        val _ = runConnectedSessionAction(
                                            host.session,
                                            disconnectedMsg,
                                            onStatusError,
                                        ) {
                                            host.session.loadLandmarkSubfolder(folderId)
                                        }
                                    }
                                }
                            },
                        )
                    }

                    is LandmarkTreeDisplayRow.LandmarkItemRow -> {
                        val item = row.item
                        val assetId = remember(item, inv) {
                            inv.resolveItem(item).assetId ?: item.assetId
                        }
                        val pinned = remember(item, favorites, inv) {
                            PlacesUiLogic.isLandmarkPinned(item, favorites, inv)
                        }
                        val canMutate = remember(item, inv) {
                            PlacesUiLogic.canMutateLandmark(item, inv)
                        }
                        val resolvedDestination = remember(item, inv, resolvedLandmarks) {
                            PlacesUiLogic.resolveCachedLandmarkDestination(
                                item = item,
                                inv = inv,
                                resolvedLandmarks = resolvedLandmarks,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = (row.indentLevel * 16).dp),
                        ) {
                            PlacesLandmarkRow(
                                item = item,
                                isPinned = pinned,
                                canTeleport = isConnected && landmarkTeleportAllowed && assetId != null,
                                canTogglePin = isConnected,
                                canEdit = isConnected && canMutate && !isMutatingLandmark,
                                canDelete = isConnected && canMutate && !isMutatingLandmark,
                                canMove = isConnected && canMutate && !isMutatingLandmark && landmarkTree.destinationFolders.isNotEmpty(),
                                resolvedDestination = resolvedDestination,
                                regionHealth = placesLandmarkRegionHealth(item, inv, resolvedLandmarks, mapBlocks, mapBlocksFetchedAtMs),
                                onTeleport = {
                                    if (assetId != null) {
                                        if (runConnectedSessionAction(
                                                host.session,
                                                disconnectedMsg,
                                                onStatusError,
                                            ) {
                                                host.session.teleportToLandmark(assetId, item.name)
                                            }
                                        ) {
                                            onDismiss()
                                        }
                                    }
                                },
                                onTogglePin = {
                                    val _ = runConnectedSessionAction(
                                        host.session,
                                        disconnectedMsg,
                                        onStatusError,
                                    ) {
                                        if (pinned) {
                                            host.session.unpinLandmarkFromFavorites(item.id)
                                        } else {
                                            host.session.pinLandmarkToFavorites(item.id)
                                        }
                                    }
                                },
                                onCopySlurl = { onCopySlurl(item) },
                                onShareSlurl = { onShareSlurl(item) },
                                onPreviewOnMap = { onPreviewOnMap(item) },
                                onEdit = { onEdit(item) },
                                onMove = { onMove(item) },
                                onDelete = { onDelete(item) },
                            )
                        }
                    }
                }
            }
        }
    }
    if (favorites.isNotEmpty()) {
        Spacer(Modifier.height(6.dp))
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .testTag("places_landmarks_favorites_order_strip"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.world_places_favorites_bar_order),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(favorites, key = { "order_chip_${it.id}" }) { fav ->
                        ThemedSurface(
                            role = ThemedSurfaceRole.BADGE,
                            shape = LocalLinkpointLook.current.chipShape,
                            containerColor = cs.surfaceContainerHigh,
                            border = BorderStroke(LocalLinkpointLook.current.controlBorderWidth, cs.outlineVariant.copy(alpha = 0.6f)),
                        ) {
                            Text(
                                text = fav.name,
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
            ThemedButton(
                onClick = onRequestReorderFavorites,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("places_landmarks_reorder_favorites_button"),
            ) {
                Text(stringResource(R.string.world_places_favorites_reorder))
            }
        }
    }
}

@Composable
private fun ColumnScope.PlacesHistoryTabContent(
    host: ViewerHost,
    recentLocations: List<TeleportHistoryEntry>,
    mapBlocks: Map<Pair<Int, Int>, MapBlockInfo>,
    mapBlocksFetchedAtMs: Long,
    historySearchQuery: String,
    onHistorySearchQueryChange: (String) -> Unit,
    historySections: List<HistoryDateSection>,
    canLocationTeleport: Boolean,
    canSaveHere: Boolean,
    onDismiss: () -> Unit,
    onCopyHistorySlurl: (TeleportHistoryEntry) -> Unit,
    onSaveHistoryAsLandmark: (TeleportHistoryEntry) -> Unit,
    onShareHistoryQr: (label: String, slurl: String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    LazyColumn(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .testTag("places_history_list"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item(key = "places_history_search") {
            ThemedTextField(
                value = historySearchQuery,
                onValueChange = onHistorySearchQueryChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("places_history_search"),
                placeholder = {
                    Text(
                        text = stringResource(R.string.shell_teleport_history_dropd_search_region_or_coords),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                trailingIcon = {
                    if (historySearchQuery.isNotEmpty()) {
                        ThemedIconButton(
                            onClick = { onHistorySearchQueryChange("") },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("places_history_search_clear"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Clear,
                                contentDescription = stringResource(R.string.world_tp_history_clear_search_cd),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                },
                singleLine = true,
            )
        }
        if (recentLocations.isEmpty()) {
            item(key = "places_history_empty") {
                LinkpointStateBlock(
                    message = stringResource(R.string.world_places_empty_history),
                    scrollable = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("places_history_empty_state"),
                )
            }
        } else if (historySections.isEmpty()) {
            item(key = "places_history_empty_filter") {
                LinkpointStateBlock(
                    message = stringResource(R.string.world_places_history_empty_filter),
                    actionLabel = stringResource(R.string.world_places_clear_search),
                    onAction = { onHistorySearchQueryChange("") },
                    scrollable = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("places_history_empty_state"),
                )
            }
        } else {
            historySections.forEach { section ->
                item(key = "history_header_${section.bucket.name}") {
                    val headerLabel = when (section.bucket) {
                        HistoryDateBucket.TODAY -> stringResource(R.string.world_places_history_section_today)
                        HistoryDateBucket.YESTERDAY -> stringResource(R.string.world_places_history_section_yesterday)
                        HistoryDateBucket.EARLIER -> stringResource(R.string.world_places_history_section_earlier)
                    }
                    Text(
                        text = headerLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp, bottom = 2.dp, start = 4.dp)
                            .testTag("places_history_section_${section.bucket.name.lowercase()}"),
                    )
                }
                items(
                    items = section.entries,
                    key = { "${it.regionName}_${it.x}_${it.y}_${it.z}_${it.timestampMs}" },
                ) { entry ->
                    PlacesHistoryRow(
                        entry = entry,
                        canTeleport = canLocationTeleport,
                        canSaveLandmark = canSaveHere,
                        regionHealth = placesHistoryRegionHealth(entry, mapBlocks, mapBlocksFetchedAtMs),
                        onTeleport = {
                            if (canLocationTeleport) {
                                host.teleportToHistoryLocation(entry)
                                onDismiss()
                            }
                        },
                        onCopySlurl = { onCopyHistorySlurl(entry) },
                        onSaveAsLandmark = { onSaveHistoryAsLandmark(entry) },
                        onPreviewOnMap = {
                            host.previewRegionOnMap(entry.regionName)
                        },
                        onShowQr = {
                            val sx = entry.x.toInt()
                            val sy = entry.y.toInt()
                            val sz = entry.z.toInt()
                            val slurl = PairingPayloadCodec.encodeSlurl(entry.regionName, sx, sy, sz)
                            if (slurl != null) {
                                onShareHistoryQr("${entry.regionName} ($sx, $sy, $sz)", slurl)
                            }
                        },
                    )
                }
            }
            item(key = "places_clear_history") {
                val ctx = LocalContext.current
                val snack = LocalSnackbarHostState.current
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    ThemedButton(
                        onClick = {
                            if (snack != null) {
                                clearRecentTeleportHistoryWithUndo(host, ctx, snack)
                            } else {
                                host.clearRecentTeleportLocations()
                            }
                        },
                        variant = ThemedButtonVariant.TEXT,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("places_clear_history"),
                    ) {
                        Text(stringResource(R.string.world_places_clear_history))
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.PlacesDestinationsTabContent(
    host: ViewerHost,
    activeGrid: Grid,
    destinationsUrl: String,
    destinationsExpanded: Boolean,
    onToggleDestinationsExpanded: () -> Unit,
    destinationsReloadNonce: Int,
    onReloadDestinations: () -> Unit,
    slurlFocusRequester: FocusRequester,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    if (destinationsUrl.isBlank()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 8.dp)
                .testTag("places_destinations_empty_state"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.dest_guide_empty_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurface,
            )
            Text(
                text = stringResource(R.string.dest_guide_empty_body, activeGrid.label),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    onClick = {
                        onDismiss()
                        host.requestAppNavigation(
                            tab = "MORE",
                            moreScreen = "GRID_SEARCH",
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("places_destinations_empty_open_search"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.dest_guide_open_grid_search),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ThemedButton(
                    onClick = {
                        val _ = runCatching { slurlFocusRequester.requestFocus() }
                    },
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("places_destinations_empty_focus_slurl"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Explore,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.dest_guide_open_teleport),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    } else {
        val destinationsWebController = rememberSlurlWebViewController()
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag("places_destinations_pane"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Public,
                    contentDescription = null,
                    tint = cs.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.world_places_destinations_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                ThemedIconButton(
                    onClick = { destinationsWebController.goBack() },
                    enabled = destinationsWebController.canGoBack,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("places_destinations_back_icon"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.shell_slurl_webview_back_cd),
                        tint = if (destinationsWebController.canGoBack) {
                            cs.onSurfaceVariant
                        } else {
                            cs.onSurfaceVariant.copy(alpha = 0.38f)
                        },
                        modifier = Modifier.size(18.dp),
                    )
                }
                ThemedIconButton(
                    onClick = onReloadDestinations,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("places_destinations_reload_icon"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.world_places_destinations_reload_cd),
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
            SlurlWebView(
                url = destinationsUrl,
                reloadKey = "places-destinations-${activeGrid.key}-$destinationsReloadNonce",
                gridCacheKey = GridCacheKey.fromGrid(activeGrid),
                webViewStorage = host.webViewStorage,
                controller = destinationsWebController,
                contentDescription = stringResource(
                    R.string.shell_grid_destinations_webview_cd,
                    activeGrid.label,
                ),
                appLanguageTag = host.appLanguageTag.collectAsState().value,
                onSlurlSelected = { dest ->
                    host.pendingTeleportPrompt.value = dest
                    onDismiss()
                },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("places_destinations_webview"),
            )
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedButton(
                    onClick = onToggleDestinationsExpanded,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("places_destinations_open_fullscreen"),
                ) {
                    Icon(
                        imageVector = if (destinationsExpanded) {
                            Icons.Filled.CloseFullscreen
                        } else {
                            Icons.Filled.OpenInFull
                        },
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(
                            if (destinationsExpanded) {
                                R.string.world_places_destinations_collapse
                            } else {
                                R.string.world_places_destinations_expand
                            },
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ThemedButton(
                    onClick = onReloadDestinations,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("places_destinations_reload"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.world_places_destinations_reload),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlacesCreateLandmarkDialog(
    host: ViewerHost,
    landmarkTree: LandmarkFolderTree,
    isConnected: Boolean,
    createNameInput: String,
    onCreateNameChange: (String) -> Unit,
    createDescInput: String,
    onCreateDescChange: (String) -> Unit,
    createPinToFavorites: Boolean,
    onCreatePinChange: (Boolean) -> Unit,
    createTargetFolderId: UUID?,
    onCreateTargetFolderChange: (UUID) -> Unit,
    disconnectedMsg: String,
    createdMsg: String,
    createdPinnedMsg: String,
    createFailedMsg: String,
    onDismiss: () -> Unit,
    onFolderExpanded: (UUID) -> Unit,
    onStatus: (isError: Boolean, message: String) -> Unit,
) {
    val destinationFolders = landmarkTree.destinationFolders
    val effectiveFolderId = createTargetFolderId
        ?.takeIf { id -> destinationFolders.any { it.folderId == id } }
        ?: landmarkTree.rootFolderId
        ?: destinationFolders.firstOrNull()?.folderId
    var folderMenuExpanded by remember { mutableStateOf(false) }
    val selectedFolderLabel = destinationFolders.firstOrNull { it.folderId == effectiveFolderId }?.path
        ?: stringResource(R.string.world_places_tab_landmarks)

    ThemedDialog(
        title = stringResource(R.string.world_map_bookmark_dialog_title),
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("places_create_landmark_dialog"),
        confirmButton = {
            ThemedButton(
                enabled = isConnected,
                onClick = {
                    val pinned = createPinToFavorites
                    val cleanName = PlacesUiLogic.sanitizeLandmarkName(createNameInput).ifEmpty { null }
                    val cleanDesc = PlacesUiLogic.sanitizeLandmarkDescription(createDescInput).ifEmpty { null }
                    var createdId: UUID? = null
                    if (runConnectedSessionAction(
                            session = host.session,
                            disconnectedMessage = disconnectedMsg,
                            onDisconnected = { msg -> onStatus(true, msg) },
                        ) {
                            createdId = host.session.createLandmarkHere(
                                customName = cleanName,
                                customDescription = cleanDesc,
                                addToFavorites = pinned,
                                targetFolderId = effectiveFolderId,
                            )
                        }
                    ) {
                        onDismiss()
                        if (createdId == null) {
                            onStatus(true, createFailedMsg)
                        } else {
                            if (effectiveFolderId != null && effectiveFolderId != landmarkTree.rootFolderId) {
                                onFolderExpanded(effectiveFolderId)
                            }
                            onStatus(false, if (pinned) createdPinnedMsg else createdMsg)
                        }
                    }
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("places_create_landmark_save_button"),
            ) {
                Text(stringResource(R.string.world_map_bookmark_save))
            }
        },
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("places_create_landmark_cancel_button"),
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    ) {
        ThemedTextField(
            value = createNameInput,
            onValueChange = { onCreateNameChange(it.take(PlacesUiLogic.MAX_LANDMARK_NAME_LENGTH)) },
            label = { Text(stringResource(R.string.world_map_bookmark_name_label)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .worldTextInputFocus(host.worldInput)
                .testTag("places_create_landmark_name_input"),
        )
        Spacer(Modifier.height(8.dp))
        ThemedTextField(
            value = createDescInput,
            onValueChange = { onCreateDescChange(it.take(PlacesUiLogic.MAX_LANDMARK_DESCRIPTION_LENGTH)) },
            label = { Text(stringResource(R.string.world_places_landmark_description_label)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .worldTextInputFocus(host.worldInput)
                .testTag("places_create_landmark_description_input"),
        )
        if (destinationFolders.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            LandmarkDestinationFolderPicker(
                label = stringResource(R.string.world_places_destination_folder_label),
                selectedPath = selectedFolderLabel,
                folders = destinationFolders,
                expanded = folderMenuExpanded,
                onExpandedChange = { folderMenuExpanded = it },
                onSelect = { folder ->
                    onCreateTargetFolderChange(folder.folderId)
                    folderMenuExpanded = false
                },
                selectorTag = "places_create_landmark_folder_selector",
                optionTagPrefix = "places_create_landmark_folder_option_",
            )
        }
        Spacer(Modifier.height(8.dp))
        ThemedSwitchRow(
            title = stringResource(R.string.world_map_bookmark_pin_to_favorites),
            checked = createPinToFavorites,
            onCheckedChange = onCreatePinChange,
            modifier = Modifier.testTag("places_create_landmark_pin_switch"),
        )
    }
}

@Composable
private fun PlacesCreateFolderDialog(
    host: ViewerHost,
    landmarkTree: LandmarkFolderTree,
    isConnected: Boolean,
    newFolderNameInput: String,
    onNewFolderNameChange: (String) -> Unit,
    newFolderParentId: UUID?,
    onNewFolderParentChange: (UUID) -> Unit,
    disconnectedMsg: String,
    onDismiss: () -> Unit,
    onFolderExpanded: (UUID) -> Unit,
    onStatus: (isError: Boolean, message: String) -> Unit,
) {
    val destinationFolders = landmarkTree.destinationFolders
    val effectiveParentId = newFolderParentId
        ?.takeIf { id -> destinationFolders.any { it.folderId == id } }
        ?: landmarkTree.rootFolderId
    var parentMenuExpanded by remember { mutableStateOf(false) }
    val selectedParentLabel = destinationFolders.firstOrNull { it.folderId == effectiveParentId }?.path
        ?: stringResource(R.string.world_places_tab_landmarks)
    val cleanFolderName = PlacesUiLogic.sanitizeLandmarkName(newFolderNameInput)
    val folderCreatedTemplate = stringResource(R.string.world_places_folder_created, cleanFolderName)

    ThemedDialog(
        title = stringResource(R.string.world_places_create_folder_title),
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("places_create_folder_dialog"),
        confirmButton = {
            ThemedButton(
                enabled = isConnected && effectiveParentId != null && cleanFolderName.isNotEmpty(),
                onClick = {
                    val parentId = effectiveParentId ?: return@ThemedButton
                    if (runConnectedSessionAction(
                            session = host.session,
                            disconnectedMessage = disconnectedMsg,
                            onDisconnected = { msg -> onStatus(true, msg) },
                        ) {
                            val _ = host.session.createInventoryFolder(parentId, cleanFolderName)
                        }
                    ) {
                        onDismiss()
                        if (parentId != landmarkTree.rootFolderId) {
                            onFolderExpanded(parentId)
                        }
                        onStatus(false, folderCreatedTemplate)
                    }
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("places_create_folder_confirm_button"),
            ) {
                Text(stringResource(R.string.world_places_create_folder_button))
            }
        },
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("places_create_folder_cancel_button"),
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    ) {
        ThemedTextField(
            value = newFolderNameInput,
            onValueChange = { onNewFolderNameChange(it.take(PlacesUiLogic.MAX_LANDMARK_NAME_LENGTH)) },
            label = { Text(stringResource(R.string.world_places_create_folder_name_label)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .worldTextInputFocus(host.worldInput)
                .testTag("places_create_folder_name_input"),
        )
        if (destinationFolders.size > 1) {
            Spacer(Modifier.height(8.dp))
            LandmarkDestinationFolderPicker(
                label = stringResource(R.string.world_places_create_folder_parent_label),
                selectedPath = selectedParentLabel,
                folders = destinationFolders,
                expanded = parentMenuExpanded,
                onExpandedChange = { parentMenuExpanded = it },
                onSelect = { folder ->
                    onNewFolderParentChange(folder.folderId)
                    parentMenuExpanded = false
                },
                selectorTag = "places_create_folder_parent_selector",
                optionTagPrefix = "places_create_folder_parent_option_",
            )
        }
    }
}

@Composable
private fun PlacesMoveLandmarkDialog(
    host: ViewerHost,
    targetItem: InventoryItem,
    landmarkTree: LandmarkFolderTree,
    isConnected: Boolean,
    disconnectedMsg: String,
    onDismiss: () -> Unit,
    onFolderExpanded: (UUID) -> Unit,
    onStatus: (isError: Boolean, message: String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val destinationFolders = landmarkTree.destinationFolders
    ThemedDialog(
        title = stringResource(R.string.world_places_move_landmark_title),
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("places_move_landmark_dialog"),
        confirmButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("places_move_landmark_cancel_button"),
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (folder in destinationFolders) {
                val isCurrent = folder.folderId == targetItem.parentId
                val movedTemplate = stringResource(R.string.world_places_landmark_moved, targetItem.name, folder.name)
                ThemedClickableSurface(
                    onClick = {
                        if (runConnectedSessionAction(
                                session = host.session,
                                disconnectedMessage = disconnectedMsg,
                                onDisconnected = { msg -> onStatus(true, msg) },
                            ) {
                                host.session.moveInventoryItem(targetItem.id, folder.folderId)
                            }
                        ) {
                            onDismiss()
                            if (folder.folderId != landmarkTree.rootFolderId) {
                                onFolderExpanded(folder.folderId)
                            }
                            onStatus(false, movedTemplate)
                        }
                    },
                    enabled = isConnected && !isCurrent,
                    shape = LocalLinkpointLook.current.tileShape,
                    color = if (isCurrent) cs.surfaceContainerHigh else cs.surfaceContainerLow,
                    border = BorderStroke(LocalLinkpointLook.current.controlBorderWidth, cs.outlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("places_move_landmark_option_${folder.folderId}"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = (12 + folder.depth * 14).dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Folder,
                            contentDescription = null,
                            tint = if (isCurrent) cs.onSurfaceVariant else cs.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = folder.name,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isCurrent) cs.onSurfaceVariant else cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

internal fun clearRecentTeleportHistoryWithUndo(
    host: ViewerHost,
    context: Context,
    snack: SnackbarHostState,
) {
    val (gridKey, snapshot) = host.clearRecentTeleportLocationsWithSnapshot()
    if (snapshot.isEmpty()) return
    val msg = context.resources.getQuantityString(
        R.plurals.shell_teleport_history_cleared_undo,
        snapshot.size,
        snapshot.size,
    )
    val undoLabel = context.getString(R.string.shell_undo_action)
    host.scope.launch(Dispatchers.Main.immediate) {
        val _ = showUndoSnackbar(snack, msg, undoLabel) {
            host.restoreRecentTeleportLocations(gridKey, snapshot)
        }
    }
}

@Composable
private fun PlacesDrawerModalOverlay(
    placesTitle: String,
    isFullWidth: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (dismissOverlay: () -> Unit) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val hostSnack = LocalSnackbarHostState.current
    val localSnack = remember { SnackbarHostState() }
    val snack = hostSnack ?: localSnack
    val reducedMotion = rememberReducedMotionEnabled()
    val drawerWidthFraction by animateFloatAsState(
        targetValue = if (isFullWidth) 1f else 0.90f,
        label = "places_drawer_width_fraction",
    )
    val effectiveWidthFraction = if (reducedMotion) {
        if (isFullWidth) 1f else 0.90f
    } else {
        drawerWidthFraction
    }
    var backProgress by remember { mutableFloatStateOf(0f) }
    val scrimAlpha = PredictiveBackDefaults.computeDrawerTransform(
        progress = backProgress,
        widthPx = 0f,
        baseScrimAlpha = 0.55f,
        reducedMotion = reducedMotion,
    ).scrimAlpha
    AccessibleModalOverlayHost(
        paneTitle = placesTitle,
        onDismiss = onDismiss,
        modifier = modifier,
        scrimColor = cs.scrim.copy(alpha = scrimAlpha),
        overlayTestTag = "places_drawer_overlay",
        scrimTestTag = "places_drawer_scrim",
    ) { headerFocusRequester, dismissOverlay ->
        PredictiveBackDrawerContainer(
            onDismiss = dismissOverlay,
            onProgressChanged = { backProgress = it },
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .then(if (isFullWidth) Modifier else Modifier.widthIn(max = 420.dp))
                .fillMaxWidth(effectiveWidthFraction),
        ) {
            ThemedSurface(
                role = ThemedSurfaceRole.PANEL,
                shape = if (isFullWidth) RectangleShape else LocalLinkpointLayout.current.startDockedDrawerShape(),
                modifier = Modifier
                    .fillMaxSize()
                    .safeAreaChromePadding()
                    .imePadding()
                    .accessibleOverlayPane(placesTitle)
                    .testTag("places_drawer"),
            ) {
                CompositionLocalProvider(
                    LocalPanelHeaderFocusRequester provides headerFocusRequester,
                    LocalSnackbarHostState provides snack,
                ) {
                    content(dismissOverlay)
                }
            }
        }
        LinkpointSnackbarHost(
            hostState = snack,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .safeAreaChromePadding(),
        )
    }
}

@Composable
private fun PlacesDrawerEmbeddedPanel(
    modifier: Modifier = Modifier,
    content: @Composable (panelModifier: Modifier) -> Unit,
) {
    val hostSnack = LocalSnackbarHostState.current
    val localSnack = remember { SnackbarHostState() }
    val snack = hostSnack ?: localSnack
    Box(modifier = modifier.fillMaxWidth()) {
        CompositionLocalProvider(LocalSnackbarHostState provides snack) {
            content(
                Modifier
                    .fillMaxWidth()
                    .testTag("places_drawer"),
            )
        }
        if (hostSnack == null) {
            LinkpointSnackbarHost(
                hostState = localSnack,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

@Composable
private fun PlacesTabStrip(
    effectiveTab: PlacesTab,
    onSelectTab: (PlacesTab) -> Unit,
) {
    val tabItems = listOf(
        Triple(
            PlacesTab.FAVORITES,
            stringResource(R.string.world_places_tab_favorites),
            "places_tab_favorites",
        ),
        Triple(
            PlacesTab.LANDMARKS,
            stringResource(R.string.world_places_tab_landmarks),
            "places_tab_landmarks",
        ),
        Triple(
            PlacesTab.HISTORY,
            stringResource(R.string.world_places_tab_history),
            "places_tab_history",
        ),
        Triple(
            PlacesTab.DESTINATIONS,
            stringResource(R.string.world_places_tab_destinations),
            "places_tab_destinations",
        ),
    )
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("places_tab_strip"),
        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
    ) {
        items(tabItems, key = { it.first.name }) { (tab, label, tag) ->
            PlacesTabChip(
                label = label,
                selected = effectiveTab == tab,
                onClick = { onSelectTab(tab) },
                modifier = Modifier.testTag(tag),
            )
        }
    }
}

@Composable
private fun PlacesTabChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    ThemedClickableSurface(
        onClick = onClick,
        shape = look.chipShape,
        color = if (selected) cs.primaryContainer.copy(alpha = 0.22f) else cs.surfaceContainerHigh,
        border = BorderStroke(
            width = look.controlBorderWidth,
            color = if (selected) cs.primary else cs.outlineVariant.copy(alpha = 0.5f),
        ),
        modifier = modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) cs.primary else cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun EditLandmarkDialog(
    initialName: String,
    initialDescription: String,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onSave: (name: String, description: String) -> Unit,
    modifier: Modifier = Modifier,
    nameInputModifier: Modifier = Modifier,
    descriptionInputModifier: Modifier = Modifier,
) {
    var nameInput by rememberSaveable(initialName) {
        mutableStateOf(initialName.take(PlacesUiLogic.MAX_LANDMARK_NAME_LENGTH))
    }
    var descriptionInput by rememberSaveable(initialDescription) {
        mutableStateOf(initialDescription.take(PlacesUiLogic.MAX_LANDMARK_DESCRIPTION_LENGTH))
    }
    val canSave = enabled && PlacesUiLogic.sanitizeLandmarkName(nameInput).isNotEmpty()

    ThemedDialog(
        title = stringResource(R.string.world_places_edit_landmark_title),
        onDismissRequest = onDismiss,
        modifier = modifier.testTag("landmark_edit_dialog"),
        confirmButton = {
            ThemedButton(
                enabled = canSave,
                onClick = {
                    onSave(
                        PlacesUiLogic.sanitizeLandmarkName(nameInput),
                        PlacesUiLogic.sanitizeLandmarkDescription(descriptionInput),
                    )
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("landmark_edit_save_button"),
            ) {
                Text(stringResource(R.string.world_map_bookmark_save))
            }
        },
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("landmark_edit_cancel_button"),
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    ) {
        ThemedTextField(
            value = nameInput,
            onValueChange = { nameInput = it.take(PlacesUiLogic.MAX_LANDMARK_NAME_LENGTH) },
            label = { Text(stringResource(R.string.world_map_bookmark_name_label)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .then(nameInputModifier)
                .testTag("landmark_edit_name_input"),
        )
        Spacer(Modifier.height(8.dp))
        ThemedTextField(
            value = descriptionInput,
            onValueChange = { descriptionInput = it.take(PlacesUiLogic.MAX_LANDMARK_DESCRIPTION_LENGTH) },
            label = { Text(stringResource(R.string.world_places_landmark_description_label)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .then(descriptionInputModifier)
                .testTag("landmark_edit_description_input"),
        )
    }
}

private fun placesLandmarkRegionHealth(
    item: InventoryItem,
    inv: InventoryState,
    resolvedLandmarks: Map<java.util.UUID, ResolvedLandmark>,
    mapBlocks: Map<Pair<Int, Int>, MapBlockInfo>,
    mapBlocksFetchedAtMs: Long,
): MapTiles.RegionHealth {
    val target = inv.resolveItem(item)
    val resolved = resolvedLandmarks[item.id] ?: resolvedLandmarks[target.id]
    val gx = resolved?.gridX ?: return MapTiles.RegionHealth.UNKNOWN
    val gy = resolved.gridY ?: return MapTiles.RegionHealth.UNKNOWN
    return MapTiles.regionHealth(mapBlocks[gx to gy], mapBlocksFetchedAtMs, System.currentTimeMillis())
}

private fun placesHistoryRegionHealth(
    entry: TeleportHistoryEntry,
    mapBlocks: Map<Pair<Int, Int>, MapBlockInfo>,
    mapBlocksFetchedAtMs: Long,
): MapTiles.RegionHealth {
    if (entry.regionHandle == 0L) return MapTiles.RegionHealth.UNKNOWN
    return MapTiles.regionHealth(mapBlocks[entry.gridX to entry.gridY], mapBlocksFetchedAtMs, System.currentTimeMillis())
}

@Composable
private fun LandmarkDestinationFolderPicker(
    label: String,
    selectedPath: String,
    folders: List<LandmarkDestinationFolder>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (LandmarkDestinationFolder) -> Unit,
    selectorTag: String,
    optionTagPrefix: String,
) {
    val cs = MaterialTheme.colorScheme
    Box(modifier = Modifier.fillMaxWidth()) {
        ThemedClickableSurface(
            onClick = { onExpandedChange(true) },
            shape = LocalLinkpointLook.current.tileShape,
            color = cs.surfaceContainerLow,
            border = BorderStroke(LocalLinkpointLook.current.controlBorderWidth, cs.outlineVariant.copy(alpha = 0.7f)),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .linkpointExpandableSemantics(
                    expanded = expanded,
                    role = Role.DropdownList,
                )
                .testTag(selectorTag),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Folder,
                    contentDescription = null,
                    tint = cs.primary,
                    modifier = Modifier.size(18.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = selectedPath,
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    imageVector = Icons.Filled.ExpandMore,
                    contentDescription = null,
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        ThemedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
        ) {
            for (folder in folders) {
                ThemedDropdownMenuItem(
                    text = {
                        Text(
                            text = if (folder.depth > 0) {
                                "${"  ".repeat(folder.depth)}${folder.name}"
                            } else {
                                folder.name
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Folder,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    onClick = { onSelect(folder) },
                    modifier = Modifier.testTag("$optionTagPrefix${folder.folderId}"),
                )
            }
        }
    }
}

@Composable
private fun PlacesLandmarkFolderRow(
    name: String,
    landmarkCount: Int,
    expanded: Boolean,
    indentLevel: Int,
    testTag: String,
    onToggle: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val toggleLabel = stringResource(
        if (expanded) R.string.world_places_folder_collapse_cd else R.string.world_places_folder_expand_cd,
        name,
    )
    ThemedClickableSurface(
        onClick = onToggle,
        shape = LocalLinkpointLook.current.tileShape,
        color = cs.surfaceContainer,
        border = BorderStroke(LocalLinkpointLook.current.controlBorderWidth, cs.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (indentLevel * 16).dp)
            .defaultMinSize(minHeight = 48.dp)
            .linkpointExpandableSemantics(
                expanded = expanded,
                role = Role.Button,
                onClickLabel = toggleLabel,
            )
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (expanded) Icons.Filled.ExpandMore else Icons.Filled.ChevronRight,
                contentDescription = null,
                tint = cs.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Icon(
                imageVector = Icons.Filled.Folder,
                contentDescription = null,
                tint = cs.primary,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = "$name ($landmarkCount)",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun PlacesPanelHeaderActions(
    currentRegion: RegionInfo?,
    canSaveHere: Boolean,
    isConnected: Boolean,
    showCollapseToggle: Boolean,
    collapsed: Boolean,
    onCreateLandmarkHere: () -> Unit,
    onShareCurrentQr: (String) -> Unit,
    onToggleCollapsed: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val regionName = currentRegion?.name?.takeIf { it.isNotBlank() }
    if (regionName != null) {
        ThemedIconButton(
            enabled = canSaveHere,
            onClick = onCreateLandmarkHere,
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("places_create_landmark_here"),
        ) {
            Icon(
                imageVector = Icons.Filled.AddLocationAlt,
                contentDescription = stringResource(R.string.world_places_create_landmark_cd),
                tint = if (isConnected) cs.primary else cs.onSurfaceVariant,
            )
        }
        ThemedIconButton(
            onClick = { onShareCurrentQr(regionName) },
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("places_share_current_qr"),
        ) {
            Icon(
                imageVector = Icons.Filled.QrCode2,
                contentDescription = stringResource(R.string.qr_places_share_current_cd),
                tint = cs.primary,
            )
        }
    }
    if (showCollapseToggle) {
        ThemedToolPanelCollapseButton(
            collapsed = collapsed,
            onToggle = onToggleCollapsed,
            testTag = "places_collapse_toggle",
        )
    }
}

@Composable
internal fun PlacesHomeActionsBar(
    currentRegion: RegionInfo?,
    currentPosition: Vec3?,
    canTeleportHome: Boolean,
    canSetHome: Boolean,
    onTeleportHome: () -> Unit,
    onSetHome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val regionName = currentRegion?.name?.trim()?.takeIf { it.isNotEmpty() }
    val locationLabel = when {
        regionName != null && currentPosition != null ->
            "$regionName (${currentPosition.x.toInt()}, ${currentPosition.y.toInt()}, ${currentPosition.z.toInt()})"

        regionName != null -> regionName

        else -> null
    }
    ThemedSurface(
        shape = LocalLinkpointLook.current.tileShape,
        containerColor = cs.surfaceContainerLow,
        border = BorderStroke(LocalLinkpointLook.current.controlBorderWidth, cs.outlineVariant.copy(alpha = 0.4f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("places_home_actions_bar"),
    ) {
        ThemedFlowActionRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalSpacing = 6.dp,
            verticalSpacing = 4.dp,
        ) {
            if (locationLabel != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .align(Alignment.CenterVertically)
                        .testTag("places_home_current_location"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Place,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = locationLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            ThemedButton(
                enabled = canTeleportHome,
                variant = ThemedButtonVariant.PRIMARY,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                onClick = onTeleportHome,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("places_teleport_home_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Home,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.world_map_teleport_home),
                    maxLines = 1,
                )
            }
            ThemedButton(
                enabled = canSetHome,
                variant = ThemedButtonVariant.TONAL,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                onClick = onSetHome,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("places_set_home_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.PushPin,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.world_map_set_home),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun PlacesLandmarkRow(
    item: InventoryItem,
    isPinned: Boolean,
    canTeleport: Boolean,
    canTogglePin: Boolean,
    canEdit: Boolean,
    canDelete: Boolean,
    onTeleport: () -> Unit,
    onTogglePin: () -> Unit,
    onCopySlurl: () -> Unit,
    onShareSlurl: () -> Unit,
    onPreviewOnMap: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    canMove: Boolean = false,
    onMove: (() -> Unit)? = null,
    folderPathLabel: String? = null,
    reorderMode: Boolean = false,
    canMoveUp: Boolean = false,
    canMoveDown: Boolean = false,
    onMoveUp: (() -> Unit)? = null,
    onMoveDown: (() -> Unit)? = null,
    regionHealth: MapTiles.RegionHealth = MapTiles.RegionHealth.UNKNOWN,
    resolvedDestination: ResolvedLandmarkDestination? = null,
) {
    val cs = MaterialTheme.colorScheme
    ThemedSurface(
        shape = LocalLinkpointLook.current.tileShape,
        containerColor = cs.surfaceContainerLow,
        border = BorderStroke(LocalLinkpointLook.current.controlBorderWidth, cs.outlineVariant.copy(alpha = 0.4f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("places_landmark_row_${item.id}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PlacesLandmarkCardHeader(
                item = item,
                isPinned = isPinned,
                canTogglePin = canTogglePin,
                canEdit = canEdit,
                canDelete = canDelete,
                canMove = canMove,
                folderPathLabel = folderPathLabel,
                resolvedDestination = resolvedDestination,
                regionHealth = regionHealth,
                reorderMode = reorderMode,
                canMoveUp = canMoveUp,
                canMoveDown = canMoveDown,
                onMoveUp = onMoveUp,
                onMoveDown = onMoveDown,
                onTogglePin = onTogglePin,
                onShareSlurl = onShareSlurl,
                onMove = onMove,
                onEdit = onEdit,
                onDelete = onDelete,
            )
            if (!reorderMode) {
                PlacesLandmarkActionFooter(
                    itemId = item.id,
                    canTeleport = canTeleport,
                    onTeleport = onTeleport,
                    onPreviewOnMap = onPreviewOnMap,
                    onCopySlurl = onCopySlurl,
                )
            }
        }
    }
}

@Composable
private fun PlacesLandmarkCardHeader(
    item: InventoryItem,
    isPinned: Boolean,
    canTogglePin: Boolean,
    canEdit: Boolean,
    canDelete: Boolean,
    canMove: Boolean,
    folderPathLabel: String?,
    resolvedDestination: ResolvedLandmarkDestination?,
    regionHealth: MapTiles.RegionHealth,
    reorderMode: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    onTogglePin: () -> Unit,
    onShareSlurl: () -> Unit,
    onMove: (() -> Unit)?,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var menuExpanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.Place,
            contentDescription = null,
            tint = cs.primary,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (resolvedDestination != null) {
                Text(
                    text = resolvedDestination.destination.toDisplayLabel(),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("places_landmark_coords_${item.id}"),
                )
            }
            if (item.description.isNotBlank()) {
                Text(
                    text = item.description,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!folderPathLabel.isNullOrBlank()) {
                Text(
                    text = folderPathLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("places_landmark_path_${item.id}"),
                )
            }
        }
        if (MapTiles.showsDestinationBadge(regionHealth)) {
            Spacer(Modifier.width(6.dp))
            RegionHealthBadge(
                health = regionHealth,
                testTag = "places_landmark_health_${item.id}",
            )
        }
        if (reorderMode && onMoveUp != null && onMoveDown != null) {
            ThemedIconButton(
                onClick = onMoveUp,
                enabled = canMoveUp,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("places_favorite_move_up_${item.id}"),
            ) {
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowUp,
                    contentDescription = stringResource(R.string.world_places_favorites_move_up_cd, item.name),
                    tint = if (canMoveUp) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.38f),
                )
            }
            ThemedIconButton(
                onClick = onMoveDown,
                enabled = canMoveDown,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("places_favorite_move_down_${item.id}"),
            ) {
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowDown,
                    contentDescription = stringResource(R.string.world_places_favorites_move_down_cd, item.name),
                    tint = if (canMoveDown) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.38f),
                )
            }
        } else {
            ThemedIconButton(
                onClick = onTogglePin,
                enabled = canTogglePin,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("places_pin_toggle_${item.id}"),
            ) {
                Icon(
                    imageVector = if (isPinned) Icons.Filled.Star else Icons.Outlined.StarBorder,
                    contentDescription = if (isPinned) {
                        stringResource(R.string.world_places_unpin_from_favorites)
                    } else {
                        stringResource(R.string.world_map_bookmark_pin_to_favorites)
                    },
                    tint = if (isPinned) cs.primary else cs.onSurfaceVariant,
                )
            }
            Box {
                ThemedIconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("places_landmark_more_${item.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = stringResource(R.string.world_places_landmark_actions_cd, item.name),
                        tint = cs.onSurfaceVariant,
                    )
                }
                ThemedDropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    ThemedDropdownMenuItem(
                        text = { Text(stringResource(R.string.world_places_action_share_qr)) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.QrCode2,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onShareSlurl()
                        },
                        modifier = Modifier.testTag("places_landmark_action_share_${item.id}"),
                    )
                    if (onMove != null) {
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.world_places_action_move_folder)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.DriveFileMove,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            enabled = canMove,
                            onClick = {
                                menuExpanded = false
                                onMove()
                            },
                            modifier = Modifier.testTag("places_landmark_action_move_${item.id}"),
                        )
                    }
                    ThemedDropdownMenuItem(
                        text = { Text(stringResource(R.string.world_places_action_rename)) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.Edit,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        enabled = canEdit,
                        onClick = {
                            menuExpanded = false
                            onEdit()
                        },
                        modifier = Modifier.testTag("places_landmark_action_edit_${item.id}"),
                    )
                    ThemedDropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.world_places_action_delete),
                                color = if (canDelete) cs.error else cs.onSurface.copy(alpha = 0.38f),
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.Delete,
                                contentDescription = null,
                                tint = if (canDelete) cs.error else cs.onSurface.copy(alpha = 0.38f),
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        enabled = canDelete,
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        },
                        modifier = Modifier.testTag("places_landmark_action_delete_${item.id}"),
                    )
                }
            }
        }
    }
}

@Composable
private fun PlacesLandmarkActionFooter(
    itemId: UUID,
    canTeleport: Boolean,
    onTeleport: () -> Unit,
    onPreviewOnMap: () -> Unit,
    onCopySlurl: () -> Unit,
) {
    ThemedFlowActionRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(end = 8.dp),
        horizontalSpacing = 6.dp,
        verticalSpacing = 6.dp,
    ) {
        ThemedButton(
            enabled = canTeleport,
            variant = ThemedButtonVariant.PRIMARY,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
            onClick = onTeleport,
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("places_landmark_action_teleport_$itemId"),
        ) {
            Icon(
                imageVector = Icons.Filled.Explore,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = stringResource(R.string.world_map_landmarks_teleport),
                maxLines = 1,
            )
        }
        ThemedButton(
            variant = ThemedButtonVariant.OUTLINED,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
            onClick = onPreviewOnMap,
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("places_landmark_action_map_$itemId"),
        ) {
            Icon(
                imageVector = Icons.Filled.Map,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = stringResource(R.string.world_places_action_show_on_map),
                maxLines = 1,
            )
        }
        ThemedButton(
            variant = ThemedButtonVariant.OUTLINED,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
            onClick = onCopySlurl,
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("places_landmark_action_copy_slurl_$itemId"),
        ) {
            Icon(
                imageVector = Icons.Filled.ContentCopy,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = stringResource(R.string.world_places_action_copy_slurl),
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun PlacesHistoryRow(
    entry: TeleportHistoryEntry,
    canTeleport: Boolean,
    onTeleport: () -> Unit,
    onPreviewOnMap: () -> Unit,
    onShowQr: () -> Unit,
    canSaveLandmark: Boolean = false,
    onCopySlurl: () -> Unit = {},
    onSaveAsLandmark: () -> Unit = {},
    regionHealth: MapTiles.RegionHealth = MapTiles.RegionHealth.UNKNOWN,
) {
    val cs = MaterialTheme.colorScheme
    var menuExpanded by remember { mutableStateOf(false) }
    val rowKey = "${entry.regionName}_${entry.timestampMs}"
    ThemedClickableSurface(
        onClick = onTeleport,
        enabled = canTeleport,
        shape = LocalLinkpointLook.current.tileShape,
        color = cs.surfaceContainerLow,
        border = BorderStroke(LocalLinkpointLook.current.controlBorderWidth, cs.outlineVariant.copy(alpha = 0.4f)),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .testTag("places_history_row_$rowKey"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.History,
                contentDescription = null,
                tint = cs.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.regionName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${entry.x.toInt()}, ${entry.y.toInt()}, ${entry.z.toInt()}",
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            if (MapTiles.showsDestinationBadge(regionHealth)) {
                Spacer(Modifier.width(6.dp))
                RegionHealthBadge(
                    health = regionHealth,
                    testTag = "places_history_health_${entry.regionName}_${entry.timestampMs}",
                )
            }
            ThemedIconButton(
                onClick = onCopySlurl,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("places_history_copy_slurl_$rowKey"),
            ) {
                Icon(
                    imageVector = Icons.Filled.ContentCopy,
                    contentDescription = stringResource(R.string.world_places_history_copy_slurl_cd, entry.regionName),
                    tint = cs.primary,
                )
            }
            ThemedIconButton(
                onClick = onSaveAsLandmark,
                enabled = canSaveLandmark,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("places_history_save_landmark_$rowKey"),
            ) {
                Icon(
                    imageVector = Icons.Filled.AddLocationAlt,
                    contentDescription = stringResource(R.string.world_places_history_save_landmark_cd, entry.regionName),
                    tint = if (canSaveLandmark) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.38f),
                )
            }
            Box {
                ThemedIconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("places_history_more_$rowKey"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = stringResource(R.string.world_places_landmark_actions_cd, entry.regionName),
                        tint = cs.onSurfaceVariant,
                    )
                }
                ThemedDropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    ThemedDropdownMenuItem(
                        text = { Text(stringResource(R.string.world_places_action_copy_slurl)) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.ContentCopy,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onCopySlurl()
                        },
                        modifier = Modifier.testTag("places_history_action_copy_slurl_$rowKey"),
                    )
                    ThemedDropdownMenuItem(
                        text = { Text(stringResource(R.string.world_places_history_save_landmark)) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.AddLocationAlt,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        enabled = canSaveLandmark,
                        onClick = {
                            menuExpanded = false
                            onSaveAsLandmark()
                        },
                        modifier = Modifier.testTag("places_history_action_save_landmark_$rowKey"),
                    )
                    ThemedDropdownMenuItem(
                        text = { Text(stringResource(R.string.world_places_action_show_on_map)) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.Map,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onPreviewOnMap()
                        },
                        modifier = Modifier.testTag("places_history_action_map_$rowKey"),
                    )
                    ThemedDropdownMenuItem(
                        text = { Text(stringResource(R.string.world_places_action_share_qr)) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.QrCode2,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onShowQr()
                        },
                        modifier = Modifier.testTag("places_history_qr_$rowKey"),
                    )
                }
            }
        }
    }
}
