package app.linkpoint.viewer.ui

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Landscape
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.ui.graphics.vector.ImageVector
import app.linkpoint.viewer.R

/**
 * Canonical 12-destination navigation model aligned with `NAV_ALL` in linkpoint-design.
 *
 * - Wide navigation rails, LCARS spines, and scrollable top pivots render all 12 [ALL_ITEMS].
 * - Compact phone bottom bars (`< 680.dp`) render the 6-item [COMPACT_ITEMS] projection so
 *   touch targets remain `>= 48.dp` without label truncation.
 */
enum class NavDestination(
    val label: String,
    @param:StringRes val labelRes: Int,
    @param:StringRes val railLabelRes: Int,
    val icon: ImageVector,
    val isCompactPrimary: Boolean,
    val testTagKey: String,
) {
    CHAT(
        label = "Chat",
        labelRes = R.string.tab_chat,
        railLabelRes = R.string.tab_chat,
        icon = Icons.AutoMirrored.Filled.Chat,
        isCompactPrimary = true,
        testTagKey = "chat",
    ),
    FRIENDS(
        label = "Friends",
        labelRes = R.string.tab_people,
        railLabelRes = R.string.tab_friends,
        icon = Icons.Filled.People,
        isCompactPrimary = true,
        testTagKey = "people",
    ),
    RADAR(
        label = "Radar",
        labelRes = R.string.tab_radar,
        railLabelRes = R.string.tab_radar,
        icon = Icons.Filled.Radar,
        isCompactPrimary = true,
        testTagKey = "radar",
    ),
    MAP(
        label = "Map",
        labelRes = R.string.tab_map,
        railLabelRes = R.string.tab_map,
        icon = Icons.Filled.Map,
        isCompactPrimary = true,
        testTagKey = "map",
    ),
    WORLD(
        label = "3D World",
        labelRes = R.string.tab_world,
        railLabelRes = R.string.tab_world_rail,
        icon = Icons.Filled.Public,
        isCompactPrimary = true,
        testTagKey = "world",
    ),
    INVENTORY(
        label = "Inventory",
        labelRes = R.string.tab_inventory,
        railLabelRes = R.string.tab_inventory_rail,
        icon = Icons.Filled.Inventory2,
        isCompactPrimary = false,
        testTagKey = "inventory",
    ),
    OUTFITS(
        label = "Outfits",
        labelRes = R.string.tab_outfits,
        railLabelRes = R.string.tab_outfits,
        icon = Icons.Filled.Checkroom,
        isCompactPrimary = false,
        testTagKey = "outfits",
    ),
    OBJECTS(
        label = "Objects",
        labelRes = R.string.tab_objects,
        railLabelRes = R.string.tab_objects,
        icon = Icons.Filled.ViewInAr,
        isCompactPrimary = false,
        testTagKey = "objects",
    ),
    PARCEL(
        label = "Parcel",
        labelRes = R.string.tab_parcel,
        railLabelRes = R.string.tab_parcel,
        icon = Icons.Filled.Landscape,
        isCompactPrimary = false,
        testTagKey = "parcel",
    ),
    TRANSACTIONS(
        label = "Transactions",
        labelRes = R.string.tab_transactions,
        railLabelRes = R.string.tab_transactions_rail,
        icon = Icons.Filled.AccountBalanceWallet,
        isCompactPrimary = false,
        testTagKey = "transactions",
    ),
    MUTE_LIST(
        label = "Mute List",
        labelRes = R.string.tab_mute_list,
        railLabelRes = R.string.tab_mute_list_rail,
        icon = Icons.AutoMirrored.Filled.VolumeOff,
        isCompactPrimary = false,
        testTagKey = "mute_list",
    ),
    MORE(
        label = "More",
        labelRes = R.string.tab_more,
        railLabelRes = R.string.tab_more,
        icon = Icons.Filled.MoreHoriz,
        isCompactPrimary = true,
        testTagKey = "more",
    ),
    ;

    /** Maps this destination to the legacy 5-item [Tab] enum for telemetry & back-stack compat. */
    fun toCompatTab(): Tab = when (this) {
        CHAT -> Tab.CHAT
        FRIENDS, RADAR -> Tab.PEOPLE
        MAP -> Tab.MAP
        WORLD -> Tab.WORLD
        INVENTORY, OUTFITS, OBJECTS, PARCEL, TRANSACTIONS, MUTE_LIST, MORE -> Tab.MORE
    }

    /** Returns the unread badge count for this destination from [LocalTabBadges]. */
    fun badgeCount(badges: Map<Tab, Int>): Int = when (this) {
        CHAT -> badges[Tab.CHAT] ?: 0
        FRIENDS -> badges[Tab.PEOPLE] ?: 0
        MAP -> badges[Tab.MAP] ?: 0
        WORLD -> badges[Tab.WORLD] ?: 0
        MORE -> badges[Tab.MORE] ?: 0
        else -> 0
    }

    /** Maps wide-rail secondary destinations to their `MoreScreen` telemetry identifier. */
    fun toCompatMoreSubscreen(): String? = when (this) {
        INVENTORY -> "INVENTORY"
        OUTFITS -> "OUTFITS"
        OBJECTS -> "AREA_SEARCH"
        PARCEL -> "PARCEL"
        TRANSACTIONS -> "TRANSACTIONS"
        MUTE_LIST -> "BLOCKED"
        else -> null
    }

    /** Projects any wide-only destination to [MORE] for compact 6-item bottom bar highlighting. */
    fun compactSelection(): NavDestination = if (isCompactPrimary) this else MORE

    companion object {
        /** All 12 canonical primary destinations for wide rails, LCARS spines, and pivots. */
        val ALL_ITEMS: List<NavDestination> = entries

        /** 6-item compact projection for phone bottom bars (`< 680.dp`). */
        val COMPACT_ITEMS: List<NavDestination> = entries.filter { it.isCompactPrimary }

        fun fromCompatTab(tab: Tab): NavDestination = when (tab) {
            Tab.CHAT -> CHAT
            Tab.PEOPLE -> FRIENDS
            Tab.MAP -> MAP
            Tab.WORLD -> WORLD
            Tab.MORE -> MORE
        }

        /** Resolves both canonical 12-destination names and legacy [Tab] / MCP route names. */
        fun fromRouteName(raw: String): NavDestination? {
            val normalized = raw.trim().uppercase()
            return when (normalized) {
                "PEOPLE", "FRIENDS" -> FRIENDS
                "BLOCKED", "MUTED", "MUTE_LIST" -> MUTE_LIST
                "AREA_SEARCH", "OBJECTS" -> OBJECTS
                "L$", "WALLET", "TRANSACTIONS" -> TRANSACTIONS
                else -> entries.firstOrNull { it.name == normalized }
            }
        }
    }
}

/**
 * Pure navigation decision for incoming IM and Group Chat deep links.
 *
 * On wide viewports (`>= 840.dp`) while the 3D world is active, focuses [SplitCockpitPane.CHAT]
 * inside `AdaptiveSplitCockpitPane` without leaving [NavDestination.WORLD].
 */
data class DeepLinkNavResult(
    val destination: NavDestination,
    val enableSplitCockpit: Boolean,
    val splitPane: SplitCockpitPane?,
    val exitZenMode: Boolean = true,
)

internal fun resolveDeepLinkNavigation(
    currentDestination: NavDestination,
    isSplitViewport: Boolean,
): DeepLinkNavResult = if (currentDestination == NavDestination.WORLD && isSplitViewport) {
    DeepLinkNavResult(
        destination = NavDestination.WORLD,
        enableSplitCockpit = true,
        splitPane = SplitCockpitPane.CHAT,
        exitZenMode = true,
    )
} else {
    DeepLinkNavResult(
        destination = NavDestination.CHAT,
        enableSplitCockpit = false,
        splitPane = null,
        exitZenMode = true,
    )
}
