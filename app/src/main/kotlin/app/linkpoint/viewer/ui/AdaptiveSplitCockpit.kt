package app.linkpoint.viewer.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Landscape
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.accessibleOverlayPane
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.audioSelectable
import app.linkpoint.viewer.ui.components.linkpointExpandableState
import app.linkpoint.viewer.ui.components.rememberUiAudioPerformer

internal val SPLIT_COCKPIT_MIN_WIDTH_DP: Dp = 840.dp
internal val SPLIT_COCKPIT_WIDE_WIDTH_DP: Dp = 960.dp

/** Switchable docked supporting pane tabs for Tablets & Foldables (>= 840dp). */
enum class SplitCockpitPane(@param:StringRes val labelRes: Int, val icon: ImageVector) {
    CHAT(R.string.tab_chat, Icons.AutoMirrored.Filled.Chat),
    PEOPLE(R.string.tab_people, Icons.Filled.People),
    INVENTORY(R.string.tab_inventory, Icons.Filled.Inventory2),
    MAP(R.string.tab_map, Icons.Filled.Map),
    SEARCH(R.string.shell_split_cockpit_pane_search, Icons.Filled.Search),
    OUTFITS(R.string.tab_outfits, Icons.Filled.Checkroom),
    VOICE(R.string.shell_split_cockpit_pane_voice, Icons.Filled.RecordVoiceOver),
    OBJECTS(R.string.tab_objects, Icons.Filled.ViewInAr),
    PARCEL(R.string.tab_parcel, Icons.Filled.Landscape),
    SOUND(R.string.shell_split_cockpit_pane_sound, Icons.AutoMirrored.Filled.VolumeUp),
}

/** Cockpit-only tools that do not have dedicated primary entries on the persistent wide rail. */
internal val COCKPIT_ONLY_TOOLS: List<SplitCockpitPane> = listOf(
    SplitCockpitPane.SEARCH,
    SplitCockpitPane.VOICE,
    SplitCockpitPane.SOUND,
)

/** Evaluates split-cockpit eligibility using total window width (`>= 840.dp`). */
internal fun isSplitCockpitEligible(windowWidthDp: Dp): Boolean = windowWidthDp >= SPLIT_COCKPIT_MIN_WIDTH_DP

/**
 * Returns `(worldWeight, dockedPaneWeight)` for the split cockpit:
 * - `0.60f / 0.40f` for foldables (`840.dp` to `959.dp`)
 * - `0.64f / 0.36f` for wide tablets (`>= 960.dp`)
 */
internal fun splitCockpitWeights(windowWidthDp: Dp): Pair<Float, Float> = if (windowWidthDp >= SPLIT_COCKPIT_WIDE_WIDTH_DP) {
    0.64f to 0.36f
} else {
    0.60f to 0.40f
}

internal fun SplitCockpitPane.badgeCount(destinationBadges: Map<NavDestination, Int>): Int = when (this) {
    SplitCockpitPane.CHAT -> destinationBadges[NavDestination.CHAT] ?: 0
    SplitCockpitPane.PEOPLE -> destinationBadges[NavDestination.FRIENDS] ?: 0
    else -> 0
}

/** Maps a wide-rail [NavDestination] to its dockable [SplitCockpitPane], if supported. */
internal fun NavDestination.toSplitCockpitPane(): SplitCockpitPane? = when (this) {
    NavDestination.CHAT -> SplitCockpitPane.CHAT
    NavDestination.FRIENDS -> SplitCockpitPane.PEOPLE
    NavDestination.INVENTORY -> SplitCockpitPane.INVENTORY
    NavDestination.MAP -> SplitCockpitPane.MAP
    NavDestination.OUTFITS -> SplitCockpitPane.OUTFITS
    NavDestination.OBJECTS -> SplitCockpitPane.OBJECTS
    NavDestination.PARCEL -> SplitCockpitPane.PARCEL
    else -> null
}

/** Maps a docked [SplitCockpitPane] back to its primary wide-rail [NavDestination] for highlight & expand. */
internal fun SplitCockpitPane.toDockedNavDestination(): NavDestination? = when (this) {
    SplitCockpitPane.CHAT -> NavDestination.CHAT
    SplitCockpitPane.PEOPLE -> NavDestination.FRIENDS
    SplitCockpitPane.INVENTORY -> NavDestination.INVENTORY
    SplitCockpitPane.MAP -> NavDestination.MAP
    SplitCockpitPane.OUTFITS -> NavDestination.OUTFITS
    SplitCockpitPane.OBJECTS -> NavDestination.OBJECTS
    SplitCockpitPane.PARCEL -> NavDestination.PARCEL
    SplitCockpitPane.SEARCH, SplitCockpitPane.VOICE, SplitCockpitPane.SOUND -> null
}

/** Maps cockpit-only panes that have a full-screen `MoreScreen` destination. */
internal fun SplitCockpitPane.toMoreSubscreenKey(): String? = when (this) {
    SplitCockpitPane.SEARCH -> "GRID_SEARCH"
    SplitCockpitPane.SOUND -> "SOUND"
    else -> null
}

internal data class ShellDestinationSelectionResult(
    val destination: NavDestination,
    val splitPaneTab: SplitCockpitPane,
)

/**
 * Pure navigation resolver for persistent wide-rail taps: while in [NavDestination.WORLD] with
 * the split cockpit open, tapping any dockable destination updates [splitPaneTab] in-place
 * without leaving the live 3D world.
 */
internal fun resolveShellDestinationSelection(
    tapped: NavDestination,
    currentDestination: NavDestination,
    currentSplitPane: SplitCockpitPane,
    isSplitCockpitOpen: Boolean,
): ShellDestinationSelectionResult {
    if (isSplitCockpitOpen && currentDestination == NavDestination.WORLD) {
        val dockablePane = tapped.toSplitCockpitPane()
        if (dockablePane != null) {
            return ShellDestinationSelectionResult(
                destination = NavDestination.WORLD,
                splitPaneTab = dockablePane,
            )
        }
    }
    return ShellDestinationSelectionResult(
        destination = tapped,
        splitPaneTab = currentSplitPane,
    )
}

internal fun shouldRouteChatTriggerToDockedCockpit(
    currentDestination: NavDestination,
    splitCockpitAvailable: Boolean,
): Boolean = currentDestination == NavDestination.WORLD && splitCockpitAvailable

/**
 * Resolves the live [ScreenSubViewRegistry] key for the active docked [SplitCockpitPane],
 * returning `null` for panes that own their own tabs or have no sub-views.
 */
internal fun resolveSplitCockpitSubViewKey(
    pane: SplitCockpitPane,
    activePeopleHubTab: String? = null,
): String? = when (pane) {
    SplitCockpitPane.CHAT -> ScreenSubViewRegistry.SCREEN_CHAT

    SplitCockpitPane.PEOPLE -> when (activePeopleHubTab) {
        PeopleHubTab.NEARBY.name -> ScreenSubViewRegistry.SCREEN_RADAR
        PeopleHubTab.GROUPS.name -> ScreenSubViewRegistry.SCREEN_GROUPS
        PeopleHubTab.RECENT.name, PeopleHubTab.CONTACTS.name -> null
        else -> ScreenSubViewRegistry.SCREEN_PEOPLE
    }

    SplitCockpitPane.INVENTORY -> ScreenSubViewRegistry.SCREEN_INVENTORY

    SplitCockpitPane.MAP -> ScreenSubViewRegistry.SCREEN_MAP

    SplitCockpitPane.SEARCH -> ScreenSubViewRegistry.SCREEN_SEARCH

    SplitCockpitPane.OUTFITS -> ScreenSubViewRegistry.SCREEN_OUTFITS

    SplitCockpitPane.OBJECTS -> ScreenSubViewRegistry.SCREEN_OBJECTS

    SplitCockpitPane.PARCEL -> ScreenSubViewRegistry.SCREEN_PARCEL

    SplitCockpitPane.VOICE,
    SplitCockpitPane.SOUND,
    -> null
}

/**
 * Adaptive Tablet & Foldable Split-Screen Cockpit supporting pane docked beside the live 3D
 * `WorldScreen`. Wrapped in [ThemedToolPanel] and driven by [LocalLinkpointLook] so all 21
 * Linkpoint Layout Packs render native borders, headers, dividers, and embedded sub-view bars.
 */
@Composable
fun AdaptiveSplitCockpitPane(
    host: ViewerHost,
    selected: SplitCockpitPane,
    onSelect: (SplitCockpitPane) -> Unit,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
    onExpandFullScreen: (() -> Unit)? = null,
) {
    val look = LocalLinkpointLook.current
    val cs = MaterialTheme.colorScheme
    val windowPosture = LocalWindowPosture.current
    val performUiAudio = rememberUiAudioPerformer()
    val activePeopleHubTab by host.activePeopleHubTab.collectAsState()
    val cockpitSubViewKey = resolveSplitCockpitSubViewKey(
        pane = selected,
        activePeopleHubTab = activePeopleHubTab,
    )
    val selectedLabel = stringResource(selected.labelRes)
    var toolsMenuExpanded by remember { mutableStateOf(false) }

    ThemedToolPanel(
        title = selectedLabel,
        accentColor = cs.primary,
        onClose = {
            performUiAudio(UiInteractionSound.DRAWER_CLOSE)
            onCollapse()
        },
        playCloseSound = false,
        closeTestTag = "split_cockpit_collapse",
        closeContentDescription = stringResource(
            if (windowPosture.isTabletop) {
                R.string.shell_root_collapse_bottom_cockpit
            } else {
                R.string.shell_root_collapse_side_cockpit
            },
        ),
        fillHeight = true,
        bodyPaddingOverride = PaddingValues(0.dp),
        bodySpacingOverride = 0.dp,
        headerActions = {
            val headerContentTint = LocalContentColor.current
            val toolsCd = stringResource(R.string.shell_root_split_cockpit_tools_cd)
            val toolsLabel = stringResource(R.string.shell_root_split_cockpit_tools)
            Box {
                Surface(
                    shape = look.chipShape,
                    color = headerContentTint.copy(alpha = 0.12f),
                    contentColor = headerContentTint,
                    border = BorderStroke(look.controlBorderWidth, headerContentTint.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .clip(look.chipShape)
                        .audioClickable(
                            role = Role.Button,
                            onClick = {
                                toolsMenuExpanded = true
                            },
                        )
                        .semantics(mergeDescendants = true) {
                            contentDescription = toolsCd
                        }
                        .linkpointExpandableState(
                            expanded = toolsMenuExpanded,
                            expandedStateLabel = stringResource(R.string.a11y_state_expanded),
                            collapsedStateLabel = stringResource(R.string.a11y_state_collapsed),
                        )
                        .testTag("split_cockpit_tools_menu_trigger"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = null,
                            tint = headerContentTint,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = if (look.uppercaseLabels) toolsLabel.uppercase() else toolsLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = headerContentTint,
                            maxLines = 1,
                        )
                    }
                }
                if (toolsMenuExpanded) {
                    val density = LocalDensity.current
                    val menuOffsetY = with(density) { 52.dp.roundToPx() }
                    Popup(
                        alignment = Alignment.TopEnd,
                        offset = IntOffset(0, menuOffsetY),
                        onDismissRequest = { toolsMenuExpanded = false },
                        properties = PopupProperties(focusable = true),
                    ) {
                        Surface(
                            shape = look.panelShape,
                            color = look.panelSurface,
                            contentColor = cs.onSurface,
                            border = BorderStroke(
                                width = look.controlBorderWidth.coerceAtLeast(1.dp),
                                color = look.controlBorder,
                            ),
                            tonalElevation = look.cardElevation.coerceAtLeast(4.dp),
                            shadowElevation = 8.dp,
                            modifier = Modifier
                                .widthIn(min = 188.dp, max = 240.dp)
                                .accessibleOverlayPane(toolsCd)
                                .testTag("split_cockpit_tools_menu"),
                        ) {
                            Column(
                                modifier = Modifier
                                    .width(IntrinsicSize.Max)
                                    .padding(vertical = 4.dp)
                                    .selectableGroup(),
                            ) {
                                for (pane in COCKPIT_ONLY_TOOLS) {
                                    val isSelected = selected == pane
                                    val rawPaneLabel = stringResource(pane.labelRes)
                                    val displayPaneLabel = if (look.uppercaseLabels) {
                                        rawPaneLabel.uppercase()
                                    } else {
                                        rawPaneLabel
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .height(IntrinsicSize.Min)
                                            .background(
                                                if (isSelected) {
                                                    cs.primary.copy(alpha = 0.12f)
                                                } else {
                                                    Color.Transparent
                                                },
                                            )
                                            .audioSelectable(
                                                selected = isSelected,
                                                role = Role.Tab,
                                                sound = UiInteractionSound.TAB_SWITCH,
                                                onClick = {
                                                    toolsMenuExpanded = false
                                                    onSelect(pane)
                                                },
                                            )
                                            .testTag("split_pane_tab_${pane.name.lowercase()}"),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .width(3.dp)
                                                .fillMaxHeight()
                                                .background(if (isSelected) cs.primary else Color.Transparent),
                                        )
                                        Row(
                                            modifier = Modifier
                                                .weight(1f)
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            Icon(
                                                imageVector = pane.icon,
                                                contentDescription = null,
                                                tint = if (isSelected) cs.primary else cs.onSurfaceVariant,
                                                modifier = Modifier.size(20.dp),
                                            )
                                            Text(
                                                text = displayPaneLabel,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (isSelected) cs.primary else cs.onSurface,
                                                modifier = Modifier.weight(1f),
                                                maxLines = 1,
                                            )
                                            if (isSelected) {
                                                Icon(
                                                    imageVector = Icons.Filled.Check,
                                                    contentDescription = null,
                                                    tint = cs.primary,
                                                    modifier = Modifier.size(18.dp),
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
            if (onExpandFullScreen != null) {
                ThemedIconButton(
                    onClick = {
                        performUiAudio(UiInteractionSound.TAB_SWITCH)
                        onExpandFullScreen()
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("split_cockpit_expand_fullscreen"),
                    playInteractionSound = false,
                ) {
                    Icon(
                        imageVector = Icons.Filled.OpenInFull,
                        contentDescription = stringResource(
                            R.string.shell_root_split_cockpit_expand_fullscreen,
                            selectedLabel,
                        ),
                        tint = headerContentTint,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        },
        modifier = modifier.testTag("adaptive_split_cockpit_pane"),
    ) {
        if (ScreenSubViewRegistry.hasLiveShellConsumer(cockpitSubViewKey)) {
            SubViewBarHost(
                host = host,
                screenKey = cockpitSubViewKey,
                hideOnLcars = false,
            )
            HorizontalDivider(color = cs.outlineVariant)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            CompositionLocalProvider(LocalCockpitDragEnabled provides true) {
                when (selected) {
                    SplitCockpitPane.CHAT -> ChatScreen(host)
                    SplitCockpitPane.PEOPLE -> PeopleHubScreen(host)
                    SplitCockpitPane.INVENTORY -> InventoryScreen(host)
                    SplitCockpitPane.MAP -> MapScreen(host)
                    SplitCockpitPane.SEARCH -> GridSearchScreen(host)
                    SplitCockpitPane.OUTFITS -> OutfitsAppearanceScreen(host)
                    SplitCockpitPane.VOICE -> Box(Modifier.fillMaxSize().padding(10.dp)) { VoiceControlsSheet(host = host) }
                    SplitCockpitPane.OBJECTS -> Box(Modifier.fillMaxSize().padding(10.dp)) { AreaSearchPanel(host = host) }
                    SplitCockpitPane.PARCEL -> ParcelAdminScreen(host)
                    SplitCockpitPane.SOUND -> SoundScreen(host)
                }
            }
        }
    }
}
