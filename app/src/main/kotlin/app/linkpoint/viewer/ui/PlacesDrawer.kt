package app.linkpoint.viewer.ui

import android.content.ClipData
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
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.tools.PairingPayloadCodec
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.AccessibleModalOverlayHost
import app.linkpoint.viewer.ui.components.LocalPanelHeaderFocusRequester
import app.linkpoint.viewer.ui.components.PredictiveBackDefaults
import app.linkpoint.viewer.ui.components.PredictiveBackDrawerContainer
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedSwitch
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.accessibleOverlayPane
import app.linkpoint.viewer.ui.components.rememberReducedMotionEnabled
import app.linkpoint.viewer.ui.components.rememberUiAudioPerformer
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import app.linkpoint.viewer.ui.qr.QrPairingSheet
import app.linkpoint.viewer.ui.qr.QrSummaryRow
import kotlinx.coroutines.launch

internal enum class PlacesTab {
    FAVORITES,
    LANDMARKS,
    HISTORY,
}

internal object PlacesUiLogic {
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
}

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
                    Surface(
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
                            Surface(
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
                Surface(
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

                IconButton(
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
    val showFavoritesBar by host.showFavoritesBar.collectAsState()
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by host.session.rlvaRestrictions.collectAsState()
    val landmarkTeleportAllowed = remember(rlvaEnabled, rlvaRestrictions) {
        !rlvaEnabled || host.session.rlva.canTeleportLandmark()
    }

    var selectedTab by rememberSaveable { mutableStateOf(PlacesTab.FAVORITES) }
    var landmarkFilter by rememberSaveable { mutableStateOf("") }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var qrLocationToShare by remember { mutableStateOf<Pair<String, String>?>(null) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val currentRegion by host.session.region.collectAsState()
    val currentPos by host.session.agentPosition.collectAsState()

    LaunchedEffect(isConnected) {
        if (isConnected) {
            statusMessage = null
            val _ = runConnectedSessionAction(host.session) {
                host.session.loadPlacesFolders()
            }
        }
    }

    val filteredLandmarks = remember(allLandmarks, landmarkFilter) {
        PlacesUiLogic.filterLandmarks(allLandmarks, landmarkFilter)
    }

    val placesTitle = stringResource(R.string.world_map_places)
    val reducedMotion = rememberReducedMotionEnabled()
    var backProgress by remember { mutableFloatStateOf(0f) }
    val scrimAlpha = PredictiveBackDefaults.computeDrawerTransform(
        progress = backProgress,
        widthPx = 0f,
        baseScrimAlpha = 0.55f,
        reducedMotion = reducedMotion,
    ).scrimAlpha
    val performUiAudio = rememberUiAudioPerformer()

    AccessibleModalOverlayHost(
        paneTitle = placesTitle,
        onDismiss = onDismiss,
        modifier = modifier,
        scrimColor = cs.scrim.copy(alpha = scrimAlpha),
        overlayTestTag = "places_drawer_overlay",
        scrimTestTag = "places_drawer_scrim",
    ) { headerFocusRequester ->
        PredictiveBackDrawerContainer(
            onDismiss = onDismiss,
            onProgressChanged = { backProgress = it },
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .fillMaxWidth(0.90f)
                .widthIn(max = 420.dp),
        ) {
            Surface(
                shape = LocalLinkpointLayout.current.startDockedDrawerShape(),
                color = cs.surfaceContainer,
                contentColor = cs.onSurface,
                border = BorderStroke(1.dp, cs.outlineVariant),
                tonalElevation = 8.dp,
                modifier = Modifier
                    .fillMaxSize()
                    .systemBarsPadding()
                    .imePadding()
                    .accessibleOverlayPane(placesTitle)
                    .testTag("places_drawer"),
            ) {
                CompositionLocalProvider(LocalPanelHeaderFocusRequester provides headerFocusRequester) {
                    ThemedToolPanel(
                        title = placesTitle,
                        subtitle = "${favorites.size} ${stringResource(R.string.world_places_tab_favorites)} · ${allLandmarks.size} ${stringResource(R.string.world_places_tab_landmarks)}",
                        accentColor = cs.primary,
                        onClose = {
                            performUiAudio(UiInteractionSound.DRAWER_CLOSE)
                            onDismiss()
                        },
                        closeTestTag = "places_drawer_close",
                        closeContentDescription = "Close Places",
                        headerActions = {
                            val regionName = currentRegion?.name?.takeIf { it.isNotBlank() }
                            if (regionName != null) {
                                IconButton(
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
                                color = cs.error,
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                        }

                        // Accessible Favorites Bar visibility toggle
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .toggleable(
                                    value = showFavoritesBar,
                                    role = Role.Switch,
                                    onValueChange = { host.setShowFavoritesBar(it) },
                                )
                                .padding(vertical = 4.dp)
                                .testTag("places_favorites_bar_switch"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.world_places_favorites_bar_toggle),
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurface,
                            )
                            ThemedSwitch(
                                checked = showFavoritesBar,
                                onCheckedChange = null,
                            )
                        }
                        Spacer(Modifier.height(6.dp))

                        // 3-Tab selector (48.dp minimum touch target)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            PlacesTabChip(
                                label = stringResource(R.string.world_places_tab_favorites),
                                selected = selectedTab == PlacesTab.FAVORITES,
                                onClick = { selectedTab = PlacesTab.FAVORITES },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("places_tab_favorites"),
                            )
                            PlacesTabChip(
                                label = stringResource(R.string.world_places_tab_landmarks),
                                selected = selectedTab == PlacesTab.LANDMARKS,
                                onClick = { selectedTab = PlacesTab.LANDMARKS },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("places_tab_landmarks"),
                            )
                            PlacesTabChip(
                                label = stringResource(R.string.world_places_tab_history),
                                selected = selectedTab == PlacesTab.HISTORY,
                                onClick = { selectedTab = PlacesTab.HISTORY },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("places_tab_history"),
                            )
                        }

                        Spacer(Modifier.height(10.dp))
                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                        Spacer(Modifier.height(8.dp))

                        when (selectedTab) {
                            PlacesTab.FAVORITES -> {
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
                                            PlacesLandmarkRow(
                                                item = item,
                                                isPinned = true,
                                                canTeleport = isConnected && landmarkTeleportAllowed && assetId != null,
                                                canTogglePin = isConnected,
                                                onTeleport = {
                                                    if (assetId != null) {
                                                        if (runConnectedSessionAction(
                                                                host.session,
                                                                disconnectedMsg,
                                                                { statusMessage = it },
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
                                                        { statusMessage = it },
                                                    ) {
                                                        host.session.unpinLandmarkFromFavorites(item.id)
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }

                            PlacesTab.LANDMARKS -> {
                                ThemedTextField(
                                    value = landmarkFilter,
                                    onValueChange = { landmarkFilter = it },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .worldTextInputFocus(host.worldInput)
                                        .testTag("places_landmarks_filter"),
                                    placeholder = { Text(stringResource(R.string.world_places_filter_landmarks)) },
                                    singleLine = true,
                                )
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
                                            PlacesLandmarkRow(
                                                item = item,
                                                isPinned = pinned,
                                                canTeleport = isConnected && landmarkTeleportAllowed && assetId != null,
                                                canTogglePin = isConnected,
                                                onTeleport = {
                                                    if (assetId != null) {
                                                        if (runConnectedSessionAction(
                                                                host.session,
                                                                disconnectedMsg,
                                                                { statusMessage = it },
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
                                                        { statusMessage = it },
                                                    ) {
                                                        if (pinned) {
                                                            host.session.unpinLandmarkFromFavorites(item.id)
                                                        } else {
                                                            host.session.pinLandmarkToFavorites(item.id)
                                                        }
                                                    }
                                                },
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
                                                canTeleport = isConnected,
                                                onTeleport = {
                                                    if (isConnected) {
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
                        }
                    }
                }
            }
        }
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
    Surface(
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
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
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
private fun PlacesLandmarkRow(
    item: InventoryItem,
    isPinned: Boolean,
    canTeleport: Boolean,
    canTogglePin: Boolean,
    onTeleport: () -> Unit,
    onTogglePin: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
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
            IconButton(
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
    Surface(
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
            IconButton(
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
            IconButton(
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
