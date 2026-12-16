package app.linkpoint.viewer.ui

import android.content.ClipData
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.AddLocationAlt
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryItemPropertiesUpdate
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.tools.LandmarkAssetParser
import app.linkpoint.core.tools.PairingPayloadCodec
import app.linkpoint.core.tools.ResolvedLandmark
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.AccessibleModalOverlayHost
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LocalPanelHeaderFocusRequester
import app.linkpoint.viewer.ui.components.PredictiveBackDefaults
import app.linkpoint.viewer.ui.components.PredictiveBackDrawerContainer
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedClickableSurface
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.accessibleOverlayPane
import app.linkpoint.viewer.ui.components.rememberReducedMotionEnabled
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import app.linkpoint.viewer.ui.qr.QrPairingSheet
import app.linkpoint.viewer.ui.qr.QrSummaryRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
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
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val parsed = SlurlParser.parseUrl(trimmed)
        if (parsed != null) {
            return QuickTeleportTarget(
                region = parsed.region,
                x = parsed.x.toFloat(),
                y = parsed.y.toFloat(),
                z = parsed.z.toFloat(),
            )
        }
        val parts = trimmed.split('/').map { it.trim() }.filter { it.isNotEmpty() }
        val region = parts.firstOrNull().orEmpty()
        if (region.isEmpty()) return null
        val x = parts.getOrNull(1)?.toFloatOrNull() ?: 128f
        val y = parts.getOrNull(2)?.toFloatOrNull() ?: 128f
        val z = parts.getOrNull(3)?.toFloatOrNull() ?: 25f
        return QuickTeleportTarget(region = region, x = x, y = y, z = z)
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
}

private data class LandmarkResolvedLocation(
    val regionName: String,
    val x: Int,
    val y: Int,
    val z: Int,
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

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("favorites_bar"),
        color = cs.surfaceContainerLow,
        tonalElevation = 1.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (favorites.isEmpty()) {
                    ThemedClickableSurface(
                        onClick = host::openPlacesDrawer,
                        shape = LocalLinkpointLook.current.chipShape,
                        color = cs.surfaceContainerHigh,
                        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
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
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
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
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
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
                        contentDescription = "Hide Favorites bar",
                        tint = cs.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
        }
    }
}

/**
 * Unified Places modal drawer providing one-tap access to Favorites (`typeDefault == 23`),
 * Landmarks (`typeDefault == 3`), and recent teleport History (`recentTeleportLocations`).
 */
@Composable
fun PlacesDrawer(
    host: ViewerHost,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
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
    var destinationsReloadNonce by remember { mutableIntStateOf(0) }
    var landmarkFilter by rememberSaveable { mutableStateOf("") }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(true) }
    var qrLocationToShare by remember { mutableStateOf<Pair<String, String>?>(null) }
    val slurlFocusRequester = remember { FocusRequester() }
    var showCreateLandmarkDialog by remember { mutableStateOf(false) }
    var createNameInput by remember { mutableStateOf("") }
    var createDescInput by remember { mutableStateOf("") }
    var createPinToFavorites by remember { mutableStateOf(false) }
    var landmarkToEdit by remember { mutableStateOf<Pair<InventoryItem, InventoryItem>?>(null) }
    var landmarkToDelete by remember { mutableStateOf<Pair<InventoryItem, InventoryItem>?>(null) }
    var isMutatingLandmark by remember { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val currentRegion by host.session.region.collectAsState()
    val currentParcel by host.session.parcel.collectAsState()
    val currentPos by host.session.agentPosition.collectAsState()
    val resolvedLandmarks by host.session.resolvedLandmarks.collectAsState()
    val mapBlocks by host.session.mapBlocks.collectAsState()
    val canSaveHere = PlacesUiLogic.canSaveLandmarkHere(isConnected, currentRegion?.name)
    val hasTrashFolder = remember(inv) { PlacesUiLogic.hasTrashFolder(inv) }

    val createdMsg = stringResource(R.string.world_places_landmark_created)
    val createdPinnedMsg = stringResource(R.string.world_places_landmark_created_pinned)
    val createFailedMsg = stringResource(R.string.world_places_landmark_create_failed)
    val updatedMsg = stringResource(R.string.world_places_landmark_updated)
    val updateFailedMsg = stringResource(R.string.world_places_landmark_update_failed)
    val deletedMsg = stringResource(R.string.world_places_landmark_deleted)
    val deletedPermanentlyMsg = stringResource(R.string.world_places_landmark_deleted_permanently)
    val deleteFailedMsg = stringResource(R.string.world_places_landmark_delete_failed)
    val slurlCopiedMsg = stringResource(R.string.world_places_slurl_copied)
    val pendingMsg = stringResource(R.string.world_places_landmark_pending)
    val unresolvedMsg = stringResource(R.string.world_places_landmark_unresolved)
    val readOnlyMsg = stringResource(R.string.world_places_landmark_readonly)

    fun openCreateLandmarkDialog(pinDefault: Boolean) {
        val regionName = currentRegion?.name?.takeIf { it.isNotBlank() } ?: return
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
        createPinToFavorites = pinDefault
        showCreateLandmarkDialog = true
    }

    suspend fun resolveLandmarkLocation(item: InventoryItem): LandmarkResolvedLocation? {
        val target = PlacesUiLogic.resolveEditableLandmarkTarget(item, inv)
        val cached = resolvedLandmarks[item.id] ?: resolvedLandmarks[target.id]
        val cachedRegion = cached?.regionName?.takeIf { it.isNotBlank() }
        if (cached != null && cachedRegion != null) {
            return LandmarkResolvedLocation(
                regionName = cachedRegion,
                x = cached.localX.toInt(),
                y = cached.localY.toInt(),
                z = cached.localZ.toInt(),
            )
        }
        val assetId = target.assetId ?: item.assetId
        if (assetId != null) {
            val assetData = try {
                host.session.fetchLandmarkAsset(assetId)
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
                    return LandmarkResolvedLocation(
                        regionName = regionName,
                        x = assetData.localX.toInt(),
                        y = assetData.localY.toInt(),
                        z = assetData.localZ.toInt(),
                    )
                }
            }
        }
        val hint = LandmarkAssetParser.parseLocationHint(item.name, item.description)
            ?: LandmarkAssetParser.parseLocationHint(target.name, target.description)
        return hint?.let {
            LandmarkResolvedLocation(
                regionName = it.regionName,
                x = it.localX.toInt(),
                y = it.localY.toInt(),
                z = it.localZ.toInt(),
            )
        }
    }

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
            val loc = resolveLandmarkLocation(item)
            val slurl = loc?.let { PairingPayloadCodec.encodeSlurl(it.regionName, it.x, it.y, it.z) }
            if (slurl != null) {
                clipboard.setClipEntry(
                    ClipData.newPlainText("SLurl", slurl).toClipEntry(),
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
            val loc = resolveLandmarkLocation(item)
            val slurl = loc?.let { PairingPayloadCodec.encodeSlurl(it.regionName, it.x, it.y, it.z) }
            if (loc != null && slurl != null) {
                statusMessage = null
                qrLocationToShare = "${loc.regionName} (${loc.x}, ${loc.y}, ${loc.z})" to slurl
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
            val loc = resolveLandmarkLocation(item)
            if (loc != null) {
                statusMessage = null
                host.previewRegionOnMap(loc.regionName)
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

    val placesTitle = stringResource(R.string.world_map_places)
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
                .fillMaxWidth(effectiveWidthFraction)
                .then(if (isFullWidth) Modifier else Modifier.widthIn(max = 420.dp)),
        ) {
            Surface(
                shape = if (isFullWidth) RectangleShape else LocalLinkpointLayout.current.startDockedDrawerShape(),
                color = cs.surfaceContainer,
                contentColor = cs.onSurface,
                border = BorderStroke(1.dp, cs.outlineVariant),
                tonalElevation = 8.dp,
                modifier = Modifier
                    .fillMaxSize()
                    .safeAreaChromePadding()
                    .imePadding()
                    .accessibleOverlayPane(placesTitle)
                    .testTag("places_drawer"),
            ) {
                CompositionLocalProvider(LocalPanelHeaderFocusRequester provides headerFocusRequester) {
                    ThemedToolPanel(
                        title = placesTitle,
                        subtitle = "${favorites.size} ${stringResource(R.string.world_places_tab_favorites)} · ${allLandmarks.size} ${stringResource(R.string.world_places_tab_landmarks)}",
                        accentColor = cs.primary,
                        onClose = dismissOverlay,
                        closeTestTag = "places_drawer_close",
                        closeContentDescription = "Close Places",
                        playCloseSound = false,
                        headerActions = {
                            val regionName = currentRegion?.name?.takeIf { it.isNotBlank() }
                            if (regionName != null) {
                                ThemedIconButton(
                                    enabled = canSaveHere,
                                    onClick = {
                                        openCreateLandmarkDialog(pinDefault = selectedTab == PlacesTab.FAVORITES)
                                    },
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
                                    onClick = {
                                        val sx = currentPos?.x?.toInt() ?: 128
                                        val sy = currentPos?.y?.toInt() ?: 128
                                        val sz = currentPos?.z?.toInt() ?: 30
                                        val slurl = PairingPayloadCodec.encodeSlurl(regionName, sx, sy, sz)
                                        if (slurl != null) {
                                            qrLocationToShare = "$regionName ($sx, $sy, $sz)" to slurl
                                        }
                                    },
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
                        },
                        scrollableBody = false,
                        embeddedInSheet = true,
                        fillHeight = true,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        if (!isConnected) {
                            SimulatorReconnectingBanner(testTag = "places_reconnecting_banner")
                            Spacer(Modifier.height(6.dp))
                        }
                        statusMessage?.let { msg ->
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (statusIsError) cs.error else cs.primary,
                                modifier = Modifier
                                    .padding(bottom = 6.dp)
                                    .testTag("places_status_message"),
                            )
                        }

                        // Quick-teleport SLURL / Region/x/y/z bar
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ThemedTextField(
                                value = slurlInput,
                                onValueChange = {
                                    slurlInput = it
                                    statusMessage = null
                                },
                                placeholder = { Text(stringResource(R.string.dest_teleport_slurl_label)) },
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
                                        scope.launch {
                                            if (runConnectedSessionAction(
                                                    host.session,
                                                    disconnectedMsg,
                                                    { statusMessage = it },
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

                        if (teleportHistory.canGoBack || teleportHistory.canGoForward) {
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("places_tp_back_forward_row"),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ThemedButton(
                                    onClick = {
                                        if (canLocationTeleport && runConnectedSessionAction(
                                                host.session,
                                                disconnectedMsg,
                                                { statusMessage = it },
                                            ) {
                                                host.session.teleportBack()
                                            }
                                        ) {
                                            onDismiss()
                                        }
                                    },
                                    enabled = canLocationTeleport && teleportHistory.canGoBack,
                                    variant = ThemedButtonVariant.OUTLINED,
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("places_tp_back_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(R.string.shell_root_tp_back),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                ThemedButton(
                                    onClick = {
                                        if (canLocationTeleport && runConnectedSessionAction(
                                                host.session,
                                                disconnectedMsg,
                                                { statusMessage = it },
                                            ) {
                                                host.session.teleportForward()
                                            }
                                        ) {
                                            onDismiss()
                                        }
                                    },
                                    enabled = canLocationTeleport && teleportHistory.canGoForward,
                                    variant = ThemedButtonVariant.OUTLINED,
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("places_tp_forward_button"),
                                ) {
                                    Text(
                                        text = stringResource(R.string.shell_root_tp_forward),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(6.dp))

                        // Accessible Favorites Bar visibility toggle
                        ThemedSwitchRow(
                            title = stringResource(R.string.world_places_favorites_bar_toggle),
                            checked = showFavoritesBar,
                            onCheckedChange = { host.setShowFavoritesBar(it) },
                            modifier = Modifier.testTag("places_favorites_bar_switch"),
                        )
                        Spacer(Modifier.height(6.dp))

                        // Tab selector (48.dp minimum touch target)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            PlacesTabChip(
                                label = stringResource(R.string.world_places_tab_favorites),
                                selected = effectiveTab == PlacesTab.FAVORITES,
                                onClick = {
                                    selectedTab = PlacesTab.FAVORITES
                                    host.placesDrawerTab.value = PlacesTab.FAVORITES
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("places_tab_favorites"),
                            )
                            PlacesTabChip(
                                label = stringResource(R.string.world_places_tab_landmarks),
                                selected = effectiveTab == PlacesTab.LANDMARKS,
                                onClick = {
                                    selectedTab = PlacesTab.LANDMARKS
                                    host.placesDrawerTab.value = PlacesTab.LANDMARKS
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("places_tab_landmarks"),
                            )
                            PlacesTabChip(
                                label = stringResource(R.string.world_places_tab_history),
                                selected = effectiveTab == PlacesTab.HISTORY,
                                onClick = {
                                    selectedTab = PlacesTab.HISTORY
                                    host.placesDrawerTab.value = PlacesTab.HISTORY
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("places_tab_history"),
                            )
                            PlacesTabChip(
                                label = stringResource(R.string.world_places_tab_destinations),
                                selected = effectiveTab == PlacesTab.DESTINATIONS,
                                onClick = {
                                    selectedTab = PlacesTab.DESTINATIONS
                                    host.placesDrawerTab.value = PlacesTab.DESTINATIONS
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("places_tab_destinations"),
                            )
                        }

                        Spacer(Modifier.height(10.dp))
                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                        Spacer(Modifier.height(8.dp))

                        when (effectiveTab) {
                            PlacesTab.FAVORITES -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    ThemedButton(
                                        onClick = { openCreateLandmarkDialog(pinDefault = true) },
                                        enabled = canSaveHere,
                                        variant = ThemedButtonVariant.TONAL,
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("places_favorites_save_here_button"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.AddLocationAlt,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = stringResource(R.string.world_places_save_here),
                                            maxLines = 1,
                                        )
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                if (favorites.isEmpty()) {
                                    PlacesEmptyState(stringResource(R.string.world_places_empty_favorites))
                                } else {
                                    LazyColumn(
                                        modifier = Modifier.weight(1f).fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        items(favorites, key = { it.id }) { item ->
                                            val assetId = remember(item, inv) {
                                                inv.resolveItem(item).assetId ?: item.assetId
                                            }
                                            val canMutate = remember(item, inv) {
                                                PlacesUiLogic.canMutateLandmark(item, inv)
                                            }
                                            PlacesLandmarkRow(
                                                item = item,
                                                isPinned = true,
                                                canTeleport = isConnected && landmarkTeleportAllowed && assetId != null,
                                                canTogglePin = isConnected,
                                                canEdit = isConnected && canMutate && !isMutatingLandmark,
                                                canDelete = isConnected && canMutate && !isMutatingLandmark,
                                                onTeleport = {
                                                    if (assetId != null) {
                                                        if (runConnectedSessionAction(
                                                                host.session,
                                                                disconnectedMsg,
                                                                {
                                                                    statusIsError = true
                                                                    statusMessage = it
                                                                },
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
                                                        {
                                                            statusIsError = true
                                                            statusMessage = it
                                                        },
                                                    ) {
                                                        host.session.unpinLandmarkFromFavorites(item.id)
                                                    }
                                                },
                                                onCopySlurl = { copyLandmarkSlurl(item) },
                                                onShareSlurl = { shareLandmarkSlurl(item) },
                                                onPreviewOnMap = { previewLandmarkOnMap(item) },
                                                onEdit = { requestEditLandmark(item) },
                                                onDelete = { requestDeleteLandmark(item) },
                                            )
                                        }
                                    }
                                }
                            }

                            PlacesTab.LANDMARKS -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    ThemedTextField(
                                        value = landmarkFilter,
                                        onValueChange = { landmarkFilter = it },
                                        modifier = Modifier
                                            .weight(1f)
                                            .worldTextInputFocus(host.worldInput)
                                            .testTag("places_landmarks_filter"),
                                        placeholder = { Text(stringResource(R.string.world_places_filter_landmarks)) },
                                        singleLine = true,
                                    )
                                    ThemedButton(
                                        onClick = { openCreateLandmarkDialog(pinDefault = false) },
                                        enabled = canSaveHere,
                                        variant = ThemedButtonVariant.TONAL,
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("places_landmarks_save_here_button"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.AddLocationAlt,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = stringResource(R.string.world_places_save_here),
                                            maxLines = 1,
                                        )
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                if (filteredLandmarks.isEmpty()) {
                                    PlacesEmptyState(stringResource(R.string.world_places_empty_landmarks))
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
                                            PlacesLandmarkRow(
                                                item = item,
                                                isPinned = pinned,
                                                canTeleport = isConnected && landmarkTeleportAllowed && assetId != null,
                                                canTogglePin = isConnected,
                                                canEdit = isConnected && canMutate && !isMutatingLandmark,
                                                canDelete = isConnected && canMutate && !isMutatingLandmark,
                                                onTeleport = {
                                                    if (assetId != null) {
                                                        if (runConnectedSessionAction(
                                                                host.session,
                                                                disconnectedMsg,
                                                                {
                                                                    statusIsError = true
                                                                    statusMessage = it
                                                                },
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
                                                        {
                                                            statusIsError = true
                                                            statusMessage = it
                                                        },
                                                    ) {
                                                        if (pinned) {
                                                            host.session.unpinLandmarkFromFavorites(item.id)
                                                        } else {
                                                            host.session.pinLandmarkToFavorites(item.id)
                                                        }
                                                    }
                                                },
                                                onCopySlurl = { copyLandmarkSlurl(item) },
                                                onShareSlurl = { shareLandmarkSlurl(item) },
                                                onPreviewOnMap = { previewLandmarkOnMap(item) },
                                                onEdit = { requestEditLandmark(item) },
                                                onDelete = { requestDeleteLandmark(item) },
                                            )
                                        }
                                    }
                                }
                            }

                            PlacesTab.HISTORY -> {
                                if (recentLocations.isEmpty()) {
                                    PlacesEmptyState(stringResource(R.string.world_places_empty_history))
                                } else {
                                    LazyColumn(
                                        modifier = Modifier.weight(1f).fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        items(
                                            items = recentLocations,
                                            key = { "${it.regionName}_${it.x}_${it.y}_${it.z}_${it.timestampMs}" },
                                        ) { entry ->
                                            PlacesHistoryRow(
                                                entry = entry,
                                                canTeleport = canLocationTeleport,
                                                onTeleport = {
                                                    if (canLocationTeleport) {
                                                        host.teleportToHistoryLocation(entry)
                                                        onDismiss()
                                                    }
                                                },
                                                onPreviewOnMap = {
                                                    host.previewRegionOnMap(entry.regionName)
                                                },
                                                onShowQr = {
                                                    val sx = entry.x.toInt()
                                                    val sy = entry.y.toInt()
                                                    val sz = entry.z.toInt()
                                                    val slurl = PairingPayloadCodec.encodeSlurl(entry.regionName, sx, sy, sz)
                                                    if (slurl != null) {
                                                        qrLocationToShare = "${entry.regionName} ($sx, $sy, $sz)" to slurl
                                                    }
                                                },
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    ThemedButton(
                                        onClick = { host.clearRecentTeleportLocations() },
                                        variant = ThemedButtonVariant.TEXT,
                                        modifier = Modifier
                                            .align(Alignment.End)
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("places_clear_history"),
                                    ) {
                                        Text(stringResource(R.string.world_places_clear_history))
                                    }
                                }
                            }

                            PlacesTab.DESTINATIONS -> {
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
                                        // Slim browser top bar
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
                                                onClick = { destinationsReloadNonce++ },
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
                                                onClick = { destinationsExpanded = !destinationsExpanded },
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
                                                onClick = { destinationsReloadNonce++ },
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
                        }
                    }
                }
            }
        }
    }

    if (showCreateLandmarkDialog) {
        ThemedDialog(
            title = stringResource(R.string.world_map_bookmark_dialog_title),
            onDismissRequest = { showCreateLandmarkDialog = false },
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
                                onDisconnected = { msg ->
                                    statusIsError = true
                                    statusMessage = msg
                                },
                            ) {
                                createdId = host.session.createLandmarkHere(
                                    customName = cleanName,
                                    customDescription = cleanDesc,
                                    addToFavorites = pinned,
                                )
                            }
                        ) {
                            showCreateLandmarkDialog = false
                            if (createdId == null) {
                                statusIsError = true
                                statusMessage = createFailedMsg
                            } else {
                                statusIsError = false
                                statusMessage = if (pinned) createdPinnedMsg else createdMsg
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
                    onClick = { showCreateLandmarkDialog = false },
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
                onValueChange = { createNameInput = it.take(PlacesUiLogic.MAX_LANDMARK_NAME_LENGTH) },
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
                onValueChange = { createDescInput = it.take(PlacesUiLogic.MAX_LANDMARK_DESCRIPTION_LENGTH) },
                label = { Text(stringResource(R.string.world_places_landmark_description_label)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("places_create_landmark_description_input"),
            )
            Spacer(Modifier.height(8.dp))
            ThemedSwitchRow(
                title = stringResource(R.string.world_map_bookmark_pin_to_favorites),
                checked = createPinToFavorites,
                onCheckedChange = { createPinToFavorites = it },
                modifier = Modifier.testTag("places_create_landmark_pin_switch"),
            )
        }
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
private fun PlacesTabChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    ThemedClickableSurface(
        onClick = onClick,
        shape = MaterialTheme.shapes.small,
        color = if (selected) cs.primaryContainer.copy(alpha = 0.22f) else cs.surfaceContainerHigh,
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) cs.primary else cs.outlineVariant.copy(alpha = 0.5f),
        ),
        modifier = modifier.defaultMinSize(minHeight = 48.dp),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp),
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
) {
    val cs = MaterialTheme.colorScheme
    var menuExpanded by remember { mutableStateOf(false) }
    ThemedClickableSurface(
        onClick = onTeleport,
        enabled = canTeleport,
        shape = MaterialTheme.shapes.small,
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .testTag("places_landmark_row_${item.id}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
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
                if (item.description.isNotBlank()) {
                    Text(
                        text = item.description,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            ThemedIconButton(
                onClick = onTogglePin,
                enabled = canTogglePin,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("places_pin_toggle_${item.id}"),
            ) {
                Icon(
                    imageVector = if (isPinned) Icons.Filled.Star else Icons.Outlined.StarBorder,
                    contentDescription = if (isPinned) "Unpin from Favorites" else "Pin to Favorites",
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
                DropdownMenu(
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
                        modifier = Modifier.testTag("places_landmark_action_copy_slurl_${item.id}"),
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
                            onShareSlurl()
                        },
                        modifier = Modifier.testTag("places_landmark_action_share_${item.id}"),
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
                        modifier = Modifier.testTag("places_landmark_action_map_${item.id}"),
                    )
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
private fun PlacesHistoryRow(
    entry: TeleportHistoryEntry,
    canTeleport: Boolean,
    onTeleport: () -> Unit,
    onPreviewOnMap: () -> Unit,
    onShowQr: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    ThemedClickableSurface(
        onClick = onTeleport,
        enabled = canTeleport,
        shape = MaterialTheme.shapes.small,
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp),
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
            ThemedIconButton(
                onClick = onShowQr,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("places_history_qr_${entry.regionName}_${entry.timestampMs}"),
            ) {
                Icon(
                    imageVector = Icons.Filled.QrCode2,
                    contentDescription = stringResource(R.string.qr_places_share_item_cd, entry.regionName),
                    tint = cs.primary,
                )
            }
            ThemedIconButton(
                onClick = onPreviewOnMap,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Map,
                    contentDescription = "Preview on World Map",
                    tint = cs.primary,
                )
            }
        }
    }
}

@Composable
private fun PlacesEmptyState(message: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 24.dp, horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
