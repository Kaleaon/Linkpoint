package app.linkpoint.viewer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedToolPanel

internal const val NON_WORLD_SPLIT_PRIMARY_WEIGHT = 0.56f
internal const val NON_WORLD_SPLIT_SECONDARY_WEIGHT = 0.44f

/** Display mode for the persistent Radar and Map side pane on non-detail destinations. */
enum class PersistentSidePaneMode {
    BOTH,
    RADAR,
    MAP,
    ;

    fun next(): PersistentSidePaneMode = when (this) {
        BOTH -> RADAR
        RADAR -> MAP
        MAP -> BOTH
    }
}

/** Destinations that host a contextual two-pane detail split on wide/foldable layouts. */
internal val NON_WORLD_DETAIL_DESTINATIONS: Set<NavDestination> = setOf(
    NavDestination.CHAT,
    NavDestination.INVENTORY,
    NavDestination.RADAR,
    NavDestination.OUTFITS,
    NavDestination.OBJECTS,
    NavDestination.PARCEL,
    NavDestination.TRANSACTIONS,
    NavDestination.MUTE_LIST,
)

/** Returns `true` when [this] destination renders a contextual detail pane in the 56/44 split. */
internal fun NavDestination.isDetailSplitDestination(): Boolean = this in NON_WORLD_DETAIL_DESTINATIONS

/**
 * Resolves the active horizontal split mode for non-world destinations.
 *
 * Book-posture foldables (including `600..839.dp`) and wide flat viewports (`>= 840.dp`)
 * activate the persistent 56/44 split. Narrow phone layouts (`< 600.dp`) and flat portrait
 * layouts below `840.dp` remain single-pane.
 */
internal fun resolveNonWorldSplitMode(
    availWidthDp: Float,
    posture: WindowPostureState,
): SplitCockpitMode = when {
    posture.isBook -> SplitCockpitMode.BOOK
    availWidthDp >= WIDE_SPLIT_MIN_WIDTH_DP -> SplitCockpitMode.WIDE_HORIZONTAL
    else -> SplitCockpitMode.NONE
}

/**
 * Guards the `Ctrl+K` shortcut that cycles [PersistentSidePaneMode] so it never fires while
 * typing in a text field, while a modal dialog/sheet is open, or when the persistent Radar/Map
 * pane is not visible.
 */
internal fun shouldCyclePersistentPaneOnKeyEvent(
    key: Key,
    type: KeyEventType,
    isCtrlPressed: Boolean,
    textInputFocused: Boolean,
    hasOpenModal: Boolean,
    isPersistentRadarMapVisible: Boolean,
): Boolean = type == KeyEventType.KeyDown &&
    isCtrlPressed &&
    key == Key.K &&
    !textInputFocused &&
    !hasOpenModal &&
    isPersistentRadarMapVisible

/**
 * Persistent 56/44 (or book-posture hinge-aligned) two-pane split host for non-world destinations
 * outside Login.
 *
 * Detail-capable destinations (`CHAT`, `INVENTORY`, `RADAR`, `OUTFITS`, `OBJECTS`, `PARCEL`,
 * `TRANSACTIONS`, `MUTE_LIST`) render [NonWorldDetailSidePane] on the right 44% pane; all other
 * non-Login destinations render [PersistentRadarMapPane] with a `BOTH` / `RADAR` / `MAP` toggle.
 */
@Composable
internal fun NonWorldSplitHost(
    host: ViewerHost,
    destination: NavDestination,
    splitMode: SplitCockpitMode,
    posture: WindowPostureState,
    containerOriginInWindow: Offset,
    containerWidthPx: Float,
    paneMode: PersistentSidePaneMode,
    onCyclePaneMode: () -> Unit,
    onSelectPaneMode: (PersistentSidePaneMode) -> Unit,
    modifier: Modifier = Modifier,
    primaryContent: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val secondaryContent: @Composable (Modifier) -> Unit = { paneModifier ->
        Box(
            modifier = paneModifier.testTag("non_world_split_secondary_pane"),
        ) {
            if (destination.isDetailSplitDestination()) {
                NonWorldDetailSidePane(
                    host = host,
                    destination = destination,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                PersistentRadarMapPane(
                    host = host,
                    paneMode = paneMode,
                    onCyclePaneMode = onCyclePaneMode,
                    onSelectPaneMode = onSelectPaneMode,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    when (splitMode) {
        SplitCockpitMode.BOOK -> {
            val hingeBounds = posture.hingeBoundsPx
            val geometry = hingeBounds?.let { bounds ->
                with(density) {
                    computeHingeSplitGeometry(
                        containerOriginPx = containerOriginInWindow.x,
                        containerSizePx = containerWidthPx,
                        hingeStartPx = bounds.left.toFloat(),
                        hingeEndPx = bounds.right.toFloat(),
                        minHingeGapPx = DEFAULT_MIN_CREASE_GAP_DP.dp.toPx(),
                        minPaneSizePx = DEFAULT_MIN_PANE_SIZE_DP.dp.toPx(),
                    )
                }
            }
            val hingeGapDp = with(density) {
                geometry?.hingeGapPx?.toDp() ?: DEFAULT_MIN_CREASE_GAP_DP.dp
            }
            Row(
                modifier = modifier
                    .fillMaxSize()
                    .testTag("non_world_split_host"),
            ) {
                val leadingModifier = if (geometry != null) {
                    Modifier
                        .width(with(density) { geometry.leadingSizePx.toDp() })
                        .fillMaxHeight()
                } else {
                    Modifier
                        .weight(NON_WORLD_SPLIT_PRIMARY_WEIGHT)
                        .fillMaxHeight()
                }
                Box(
                    modifier = leadingModifier.testTag("non_world_split_primary_pane"),
                ) {
                    primaryContent()
                }
                Box(
                    modifier = Modifier
                        .width(hingeGapDp)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.background)
                        .testTag("posture_hinge_spacer"),
                ) {
                    VerticalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier.align(Alignment.CenterStart),
                    )
                    VerticalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
                secondaryContent(Modifier.weight(1f).fillMaxHeight())
            }
        }

        SplitCockpitMode.WIDE_HORIZONTAL, SplitCockpitMode.TABLETOP, SplitCockpitMode.NONE -> {
            Row(
                modifier = modifier
                    .fillMaxSize()
                    .testTag("non_world_split_host"),
            ) {
                Box(
                    modifier = Modifier
                        .weight(NON_WORLD_SPLIT_PRIMARY_WEIGHT)
                        .fillMaxHeight()
                        .testTag("non_world_split_primary_pane"),
                ) {
                    primaryContent()
                }
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                secondaryContent(
                    Modifier
                        .weight(NON_WORLD_SPLIT_SECONDARY_WEIGHT)
                        .fillMaxHeight(),
                )
            }
        }
    }
}

/**
 * Contextual trailing detail pane for detail-capable destinations in the 56/44 split layout.
 */
@Composable
internal fun NonWorldDetailSidePane(
    host: ViewerHost,
    destination: NavDestination,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val region by host.session.region.collectAsState()
    val nearby by host.session.nearby.collectAsState()
    val balance by host.session.balance.collectAsState()
    val parcel by host.session.parcel.collectAsState()
    val mutes by host.session.muteList.collectAsState()

    val (panelTitle, panelSubtitle, summaryLine) = when (destination) {
        NavDestination.CHAT -> Triple(
            stringResource(R.string.tab_chat),
            region?.name ?: "—",
            "${nearby.size} nearby",
        )

        NavDestination.INVENTORY -> Triple(
            stringResource(R.string.tab_inventory),
            host.activeAccountLabel(),
            region?.name ?: "—",
        )

        NavDestination.RADAR -> Triple(
            stringResource(R.string.tab_radar),
            region?.name ?: "—",
            "${nearby.size} nearby",
        )

        NavDestination.OUTFITS -> Triple(
            stringResource(R.string.tab_outfits),
            host.activeAccountLabel(),
            region?.name ?: "—",
        )

        NavDestination.OBJECTS -> Triple(
            stringResource(R.string.tab_objects),
            region?.name ?: "—",
            parcel?.name?.ifBlank { "—" } ?: "—",
        )

        NavDestination.PARCEL -> Triple(
            stringResource(R.string.tab_parcel),
            parcel?.name?.ifBlank { "—" } ?: "—",
            "${parcel?.areaSqm ?: 0} m²",
        )

        NavDestination.TRANSACTIONS -> Triple(
            stringResource(R.string.dest_transactions_title),
            balance?.let { LocaleFormatters.formatLinden(it) } ?: LocaleFormatters.lindenFallback(),
            region?.name ?: "—",
        )

        NavDestination.MUTE_LIST -> Triple(
            stringResource(R.string.tab_mute_list),
            "${mutes.size}",
            region?.name ?: "—",
        )

        else -> Triple(
            stringResource(destination.labelRes),
            region?.name ?: "—",
            "—",
        )
    }

    Box(
        modifier = modifier
            .padding(12.dp)
            .testTag("non_world_detail_pane"),
    ) {
        ThemedToolPanel(
            title = panelTitle,
            subtitle = panelSubtitle,
            accentColor = cs.primary,
            modifier = Modifier.fillMaxSize(),
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = summaryLine,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("non_world_detail_summary"),
                )
                HorizontalDivider(color = cs.outlineVariant)
                if (destination == NavDestination.RADAR) {
                    MapScreen(host = host)
                } else {
                    RadarScreen(host = host)
                }
            }
        }
    }
}

/**
 * Persistent Radar & Map side pane rendered on non-detail destinations with a mode chip
 * cycling `BOTH` -> `RADAR` -> `MAP` (`>= 48.dp` touch target).
 */
@Composable
internal fun PersistentRadarMapPane(
    host: ViewerHost,
    paneMode: PersistentSidePaneMode,
    onCyclePaneMode: () -> Unit,
    onSelectPaneMode: (PersistentSidePaneMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val radarLabel = stringResource(R.string.tab_radar)
    val mapLabel = stringResource(R.string.tab_map)
    val bothLabel = "$radarLabel + $mapLabel"
    val activeModeLabel = when (paneMode) {
        PersistentSidePaneMode.BOTH -> bothLabel
        PersistentSidePaneMode.RADAR -> radarLabel
        PersistentSidePaneMode.MAP -> mapLabel
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(cs.surfaceContainerLow)
            .testTag("persistent_radar_map_pane"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(cs.surfaceContainer)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ThemedChip(
                selected = true,
                onClick = onCyclePaneMode,
                label = {
                    Text(
                        text = activeModeLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("persistent_pane_mode_chip"),
            )
            ThemedChip(
                selected = paneMode == PersistentSidePaneMode.RADAR,
                onClick = { onSelectPaneMode(PersistentSidePaneMode.RADAR) },
                label = { Text(radarLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("persistent_pane_mode_radar"),
            )
            ThemedChip(
                selected = paneMode == PersistentSidePaneMode.MAP,
                onClick = { onSelectPaneMode(PersistentSidePaneMode.MAP) },
                label = { Text(mapLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("persistent_pane_mode_map"),
            )
        }
        HorizontalDivider(color = cs.outlineVariant)
        when (paneMode) {
            PersistentSidePaneMode.BOTH -> {
                Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .testTag("persistent_pane_radar_section"),
                    ) {
                        RadarScreen(host = host)
                    }
                    HorizontalDivider(color = cs.outlineVariant)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .testTag("persistent_pane_map_section"),
                    ) {
                        MapScreen(host = host)
                    }
                }
            }

            PersistentSidePaneMode.RADAR -> {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("persistent_pane_radar_section"),
                ) {
                    RadarScreen(host = host)
                }
            }

            PersistentSidePaneMode.MAP -> {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("persistent_pane_map_section"),
                ) {
                    MapScreen(host = host)
                }
            }
        }
    }
}
