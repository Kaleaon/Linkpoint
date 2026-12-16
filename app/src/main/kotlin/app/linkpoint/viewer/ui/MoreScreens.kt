package app.linkpoint.viewer.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Landscape
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import app.linkpoint.core.ViewerIdentity
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.model.AvatarPickSummary
import app.linkpoint.core.model.AvatarProfile
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.DisplayNameFormat
import app.linkpoint.core.model.MuteEntry
import app.linkpoint.core.model.MuteFlags
import app.linkpoint.core.model.MuteListCodec
import app.linkpoint.core.model.MuteType
import app.linkpoint.core.scene.AreaSearchEngine
import app.linkpoint.core.scene.AreaSearchItem
import app.linkpoint.core.scene.AreaSearchQuery
import app.linkpoint.core.tools.Contact
import app.linkpoint.core.tools.Contacts
import app.linkpoint.core.tools.Ics
import app.linkpoint.core.tools.IcsEvent
import app.linkpoint.core.tools.LinkResult
import app.linkpoint.core.tools.LinkService
import app.linkpoint.core.tools.LovenseConfig
import app.linkpoint.core.tools.LovenseLocalTlsPolicy
import app.linkpoint.core.tools.PairingPayloadCodec
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.core.tools.RlvaOwnerVerificationMode
import app.linkpoint.viewer.BuildConfig
import app.linkpoint.viewer.LocalGridRuntime
import app.linkpoint.viewer.LocalGridService
import app.linkpoint.viewer.LocalGridStatus
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.input.KeyChord
import app.linkpoint.viewer.input.WorldAction
import app.linkpoint.viewer.security.BiometricGate
import app.linkpoint.viewer.security.BiometricGatePolicy
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.PaletteFamily
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.PreviewCardChrome
import app.linkpoint.viewer.theme.family
import app.linkpoint.viewer.ui.components.ChamferedCornerShape
import app.linkpoint.viewer.ui.components.EntityActionButtonStyle
import app.linkpoint.viewer.ui.components.LinkpointHaptics
import app.linkpoint.viewer.ui.components.LinkpointSnackbarHost
import app.linkpoint.viewer.ui.components.LinkpointStateBlock
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import app.linkpoint.viewer.ui.components.PredictiveBackContentHost
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.SkeletonDetail
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.StateBlockKind
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedEntityActionButton
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedRadioRow
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.bevel3DFrame
import app.linkpoint.viewer.ui.components.frutigerAeroGloss
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointFieldError
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.showUndoSnackbar
import app.linkpoint.viewer.ui.components.themedLiquidGlass
import app.linkpoint.viewer.ui.qr.QrPairingSheet
import app.linkpoint.viewer.ui.qr.QrSummaryRow
import app.linkpoint.viewer.world.GraphicsPreset
import app.linkpoint.viewer.world.GraphicsQualitySnapshot
import app.linkpoint.viewer.world.WorldRenderOptimization
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.util.UUID
import kotlin.math.roundToInt

private enum class MoreSection(
    @param:StringRes val titleRes: Int,
) {
    AVATAR_CREATION(R.string.more_section_avatar_creation),
    WORLD_SOCIAL(R.string.more_section_world_social),
    VIEWER_SYSTEM(R.string.more_section_viewer_system),
}

/** Pure back-stack logic for More sub-screens (multi-hop, cross-tab return). */
object MoreRouteStack {
    data class Step<T : Enum<T>>(
        val stack: List<T>,
        val restoredDestination: NavDestination?,
    )

    fun <T : Enum<T>> push(stack: List<T>, route: T): List<T> = if (stack.lastOrNull() == route) stack else stack + route

    fun <T : Enum<T>> stepBack(
        stack: List<T>,
        returnDestination: NavDestination?,
    ): Step<T> = when {
        stack.isEmpty() -> Step(emptyList(), null)
        stack.size == 1 -> Step(emptyList(), returnDestination)
        else -> Step(stack.dropLast(1), null)
    }

    fun <T : Enum<T>> encode(stack: List<T>): List<String> = stack.map { it.name }

    fun <T : Enum<T>> decode(names: List<String>, entries: List<T>): List<T> = names.mapNotNull { name -> entries.firstOrNull { it.name == name } }
}

private enum class MoreScreen(
    @param:StringRes val labelRes: Int,
    @param:StringRes val shortTitleRes: Int = labelRes,
    @param:StringRes val subtitleRes: Int = R.string.more_empty_subtitle,
    val icon: ImageVector = Icons.Filled.Settings,
    val section: MoreSection? = null,
    val isQuickTile: Boolean = false,
) {
    INVENTORY(
        labelRes = R.string.more_inventory_label,
        shortTitleRes = R.string.more_inventory_label,
        subtitleRes = R.string.more_inventory_subtitle,
        icon = Icons.Filled.Inventory2,
        section = null,
        isQuickTile = false,
    ),
    OUTFITS(
        labelRes = R.string.more_outfits_label,
        shortTitleRes = R.string.more_outfits_short,
        subtitleRes = R.string.more_outfits_subtitle,
        icon = Icons.Filled.Checkroom,
        isQuickTile = true,
    ),
    GRID_SEARCH(
        labelRes = R.string.more_grid_search_label,
        shortTitleRes = R.string.more_grid_search_short,
        subtitleRes = R.string.more_grid_search_subtitle,
        icon = Icons.Filled.Search,
        isQuickTile = true,
    ),
    GESTURES(
        labelRes = R.string.more_gestures_label,
        subtitleRes = R.string.more_gestures_subtitle,
        icon = Icons.Filled.RecordVoiceOver,
        section = MoreSection.AVATAR_CREATION,
    ),
    ASSET_UPLOAD(
        labelRes = R.string.more_asset_upload_label,
        subtitleRes = R.string.more_asset_upload_subtitle,
        icon = Icons.Filled.CloudUpload,
        section = MoreSection.AVATAR_CREATION,
    ),
    CONTROLS(
        labelRes = R.string.more_controls_label,
        subtitleRes = R.string.more_controls_subtitle,
        icon = Icons.Filled.Gamepad,
        section = MoreSection.AVATAR_CREATION,
    ),
    PROFILE(
        labelRes = R.string.more_profile_label,
        subtitleRes = R.string.more_profile_subtitle,
        icon = Icons.Filled.AccountCircle,
        section = null,
    ),
    AREA_SEARCH(
        labelRes = R.string.more_area_search_label,
        subtitleRes = R.string.more_area_search_subtitle,
        icon = Icons.Filled.Radar,
        section = MoreSection.WORLD_SOCIAL,
    ),
    GROUPS(
        labelRes = R.string.more_groups_label,
        subtitleRes = R.string.more_groups_subtitle,
        icon = Icons.Filled.Groups,
        section = MoreSection.WORLD_SOCIAL,
    ),
    NOTICES(
        labelRes = R.string.more_notices_label,
        subtitleRes = R.string.more_notices_subtitle,
        icon = Icons.Filled.Notifications,
        section = MoreSection.WORLD_SOCIAL,
    ),
    PARCEL(
        labelRes = R.string.more_parcel_label,
        subtitleRes = R.string.more_parcel_subtitle,
        icon = Icons.Filled.Landscape,
        section = MoreSection.WORLD_SOCIAL,
    ),
    TRANSACTIONS(
        labelRes = R.string.more_transactions_label,
        subtitleRes = R.string.more_transactions_subtitle,
        icon = Icons.Filled.AccountBalanceWallet,
        section = MoreSection.WORLD_SOCIAL,
    ),
    PLACES(
        labelRes = R.string.more_places_label,
        subtitleRes = R.string.more_places_subtitle,
        icon = Icons.Filled.Place,
        section = null,
        isQuickTile = true,
    ),
    TELEPORT(
        labelRes = R.string.more_teleport_label,
        subtitleRes = R.string.more_teleport_subtitle,
        icon = Icons.Filled.Explore,
        section = null,
    ),
    DESTINATIONS(
        labelRes = R.string.more_destinations_label,
        subtitleRes = R.string.more_destinations_subtitle,
        icon = Icons.Filled.Public,
        section = null,
    ),
    SOUND(
        labelRes = R.string.more_sound_label,
        subtitleRes = R.string.more_sound_subtitle,
        icon = Icons.AutoMirrored.Filled.VolumeUp,
        section = MoreSection.WORLD_SOCIAL,
    ),
    BLOCKED(
        labelRes = R.string.more_blocked_label,
        subtitleRes = R.string.more_blocked_subtitle,
        icon = Icons.Filled.Block,
        section = MoreSection.WORLD_SOCIAL,
    ),
    ASSET_BLACKLIST(
        labelRes = R.string.more_asset_blacklist_label,
        subtitleRes = R.string.more_asset_blacklist_subtitle,
        icon = Icons.Filled.VisibilityOff,
        section = MoreSection.WORLD_SOCIAL,
    ),
    CALENDAR(
        labelRes = R.string.more_calendar_label,
        subtitleRes = R.string.more_calendar_subtitle,
        icon = Icons.Filled.Event,
        section = MoreSection.WORLD_SOCIAL,
    ),
    MCP_AGENT(
        labelRes = R.string.more_mcp_agent_label,
        subtitleRes = R.string.more_mcp_agent_subtitle,
        icon = Icons.Filled.SmartToy,
        section = null,
    ),
    SETTINGS(
        labelRes = R.string.more_settings_label,
        shortTitleRes = R.string.shell_login_settings,
        subtitleRes = R.string.more_settings_subtitle,
        icon = Icons.Filled.Settings,
        section = null,
        isQuickTile = true,
    ),
    CACHE(
        labelRes = R.string.more_cache_label,
        subtitleRes = R.string.more_cache_subtitle,
        icon = Icons.Filled.Storage,
        section = null,
    ),
    DIAGNOSTICS(
        labelRes = R.string.more_diagnostics_label,
        subtitleRes = R.string.more_diagnostics_subtitle,
        icon = Icons.Filled.BugReport,
        section = null,
    ),
    HELP_GRID_STATUS(
        labelRes = R.string.more_help_grid_status_label,
        subtitleRes = R.string.more_help_grid_status_subtitle,
        icon = Icons.AutoMirrored.Filled.HelpOutline,
        section = MoreSection.VIEWER_SYSTEM,
    ),
    REPORT_ABUSE(
        labelRes = R.string.more_report_abuse_label,
        subtitleRes = R.string.more_report_abuse_subtitle,
        icon = Icons.Filled.Flag,
        section = MoreSection.VIEWER_SYSTEM,
    ),
    OFFLINE_GRID(
        labelRes = R.string.more_offline_grid_label,
        subtitleRes = R.string.more_offline_grid_subtitle,
        icon = Icons.Filled.Dns,
        section = null,
    ),
    GRID_CONSOLE(
        labelRes = R.string.more_grid_console_label,
        subtitleRes = R.string.more_grid_console_subtitle,
        icon = Icons.Filled.Terminal,
        section = null,
    ),
    DEVELOPER_SETTINGS(
        labelRes = R.string.more_developer_settings_label,
        icon = Icons.Filled.Build,
        section = null,
    ),
}

@Composable
fun MoreScreen(
    host: ViewerHost,
    returnDestination: NavDestination? = null,
    onReturnToDestination: (NavDestination) -> Unit = {},
) {
    var backStack by rememberSaveable(
        stateSaver = listSaver<List<String>, String>(save = { it }, restore = { it }),
    ) { mutableStateOf(emptyList()) }
    val routeStack = MoreRouteStack.decode(backStack, MoreScreen.entries)
    val screen = routeStack.lastOrNull()

    fun openRoute(
        target: MoreScreen,
        pushCurrent: Boolean = false,
    ) {
        backStack =
            MoreRouteStack.encode(
                if (pushCurrent) MoreRouteStack.push(routeStack, target) else listOf(target),
            )
    }
    val openSettingsRequested by host.openSettingsRequested.collectAsState()
    LaunchedEffect(openSettingsRequested) {
        if (openSettingsRequested) {
            backStack = MoreRouteStack.encode(listOf(MoreScreen.SETTINGS))
            host.openSettingsRequested.value = false
        }
    }
    val mcpMoreReq by host.pendingMoreNavigation.collectAsState()
    LaunchedEffect(mcpMoreReq) {
        val req = mcpMoreReq ?: return@LaunchedEffect
        val targetName = req.second
        if (targetName == null) {
            backStack = emptyList()
        } else {
            MoreScreen.entries.firstOrNull { it.name.equals(targetName, ignoreCase = true) }?.let { target ->
                when (target) {
                    MoreScreen.NOTICES -> {
                        backStack = emptyList()
                        host.openNotificationDrawer()
                    }

                    MoreScreen.PLACES -> {
                        backStack = emptyList()
                        host.openPlacesDrawer(PlacesTab.FAVORITES)
                    }

                    MoreScreen.TELEPORT -> {
                        backStack = emptyList()
                        host.openPlacesDrawer(PlacesTab.LANDMARKS)
                    }

                    MoreScreen.DESTINATIONS -> {
                        backStack = emptyList()
                        host.openPlacesDrawer(PlacesTab.DESTINATIONS)
                    }

                    else -> {
                        backStack = MoreRouteStack.encode(listOf(target))
                    }
                }
            }
        }
        host.consumeMoreNavigation(req.first)
    }
    LaunchedEffect(screen) {
        host.reportMoreSubscreen(screen?.name)
        host.setLayoutPanelVisible("blacklist", screen == MoreScreen.ASSET_BLACKLIST)
    }
    val s = screen
    val navigateBack: () -> Unit = {
        val step = MoreRouteStack.stepBack(routeStack, returnDestination)
        backStack = MoreRouteStack.encode(step.stack)
        step.restoredDestination?.let(onReturnToDestination)
    }
    if (s == null) {
        val cs = MaterialTheme.colorScheme
        val layout = LocalLinkpointLayout.current
        val look = LocalLinkpointLook.current
        val navChrome = layout.navChrome
        val presence by host.session.presenceConfig.collectAsState()
        val unreadNotifications by host.session.unreadNotificationCount.collectAsState()
        val unreadGroupNotices by host.session.unreadNoticeCount.collectAsState()
        val quickTiles = remember { MoreScreen.entries.filter { it.isQuickTile } }
        val openItem: (MoreScreen) -> Unit = { target ->
            when (target) {
                MoreScreen.REPORT_ABUSE -> host.openAbuseReport()
                MoreScreen.NOTICES -> host.openNotificationDrawer()
                MoreScreen.PLACES -> host.openPlacesDrawer(PlacesTab.FAVORITES)
                MoreScreen.TELEPORT -> host.openPlacesDrawer(PlacesTab.LANDMARKS)
                MoreScreen.DESTINATIONS -> host.openPlacesDrawer(PlacesTab.DESTINATIONS)
                else -> openRoute(target)
            }
        }

        val hubSpacing = look.listSpacing
        val profileShape = look.cardShape
        val tileShape = look.tileShape
        val sectionShape = look.cardShape
        val profileSurfaceColor = if (navChrome == NavChrome.LIQUID_GLASS) Color.Transparent else look.cardSurface
        val tileSurfaceColor = if (navChrome == NavChrome.LIQUID_GLASS) Color.Transparent else look.tileSurface
        val sectionSurfaceColor = look.sectionSurface
        val cardBorder =
            if (
                navChrome == NavChrome.LIQUID_GLASS ||
                navChrome == NavChrome.WINAMP_CLASSIC ||
                navChrome == NavChrome.WIN95_CLASSIC
            ) {
                null
            } else {
                look.cardBorder
            }

        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("more_menu_list"),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(hubSpacing.coerceAtLeast(10.dp)),
        ) {
            item(key = "my_profile") {
                val dotColor =
                    when (presence.status) {
                        PresenceStatus.ONLINE -> cs.primary
                        PresenceStatus.AWAY -> cs.tertiary
                        PresenceStatus.BUSY -> cs.error
                    }
                val residentTitle =
                    if (navChrome == NavChrome.PIP_BOY) {
                        "[ ${host.activeAccountLabel().uppercase()} ]"
                    } else {
                        host.activeAccountLabel()
                    }
                val profileDecor =
                    when (look.previewCardChrome) {
                        PreviewCardChrome.LIQUID_GLASS -> {
                            Modifier.themedLiquidGlass(
                                cornerRadius = 26.dp,
                                alpha = 0.80f,
                                refractionStrength = 0.9f,
                            )
                        }

                        PreviewCardChrome.BEVEL_3D -> {
                            Modifier.bevel3DFrame(
                                raised = true,
                                thickness = 2.dp,
                            )
                        }

                        PreviewCardChrome.FRUTIGER_AERO_GLOSS -> {
                            Modifier.frutigerAeroGloss(
                                cornerRadius = 14.dp,
                                tint = cs.surfaceContainerHigh,
                            )
                        }

                        PreviewCardChrome.SWISS_HAIRLINE,
                        PreviewCardChrome.BRUTALIST_FRAME,
                        PreviewCardChrome.SKEUOMORPH_TACTILE,
                        PreviewCardChrome.CYBERPUNK_CHAMFER,
                        PreviewCardChrome.STANDARD,
                        -> {
                            Modifier
                        }
                    }
                val profileElevation = if (look.previewCardChrome == PreviewCardChrome.SKEUOMORPH_TACTILE) {
                    look.cardElevation
                } else {
                    0.dp
                }
                val avatarBorder = when (look.previewCardChrome) {
                    PreviewCardChrome.BRUTALIST_FRAME,
                    PreviewCardChrome.SWISS_HAIRLINE,
                    PreviewCardChrome.CYBERPUNK_CHAMFER,
                    -> BorderStroke(look.controlBorderWidth, look.controlBorder)

                    PreviewCardChrome.SKEUOMORPH_TACTILE -> BorderStroke(1.dp, cs.outlineVariant)

                    else -> null
                }
                Surface(
                    shape = profileShape,
                    color = profileSurfaceColor,
                    border = cardBorder,
                    tonalElevation = profileElevation,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .then(profileDecor)
                        .clip(profileShape)
                        .clickable(role = Role.Button) { openRoute(MoreScreen.PROFILE) }
                        .testTag("more_item_my_profile"),
                ) {
                    Row(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier =
                            Modifier
                                .size(44.dp)
                                .clip(look.avatarClipShape)
                                .then(
                                    if (avatarBorder != null) {
                                        Modifier.border(avatarBorder, look.avatarClipShape)
                                    } else {
                                        Modifier
                                    },
                                )
                                .background(cs.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.AccountCircle,
                                contentDescription = null,
                                tint = cs.onPrimaryContainer,
                                modifier = Modifier.size(28.dp),
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = residentTitle,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (navChrome == NavChrome.PIP_BOY) cs.primary else cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Box(
                                    modifier =
                                    Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(dotColor),
                                )
                                Text(
                                    text =
                                    if (layout.uppercaseHeaders) {
                                        presence.status.label.uppercase()
                                    } else {
                                        presence.status.label
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                            Text(
                                text = stringResource(R.string.shell_more_my_profile_bio_picks_classifieds),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint =
                            if (navChrome == NavChrome.PIP_BOY ||
                                navChrome == NavChrome.STARGATE_COMMAND
                            ) {
                                cs.primary
                            } else {
                                cs.onSurfaceVariant
                            },
                        )
                    }
                }
            }

            item(key = "quick_tiles") {
                val metroTileColors =
                    listOf(
                        cs.primary to cs.onPrimary,
                        cs.secondary to cs.onSecondary,
                        cs.tertiary to cs.onTertiary,
                        cs.primaryContainer to cs.onPrimaryContainer,
                    )
                Column(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("more_quick_tiles"),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    quickTiles.chunked(2).forEachIndexed { rowIdx, rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rowItems.forEachIndexed { colIdx, tile ->
                                val tileIndex = rowIdx * 2 + colIdx
                                if (navChrome == NavChrome.TOP_PIVOT) {
                                    // Authentic Windows Phone 7 / Metro 0dp solid-accent Live Tile
                                    val (liveBg, liveFg) = metroTileColors[tileIndex % metroTileColors.size]
                                    Box(
                                        modifier =
                                        Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = 96.dp)
                                            .background(liveBg, RectangleShape)
                                            .clickable(role = Role.Button) { openItem(tile) }
                                            .padding(12.dp)
                                            .testTag("more_item_${tile.name.lowercase()}"),
                                    ) {
                                        Icon(
                                            imageVector = tile.icon,
                                            contentDescription = null,
                                            tint = liveFg,
                                            modifier =
                                            Modifier
                                                .size(30.dp)
                                                .align(Alignment.Center),
                                        )
                                        Text(
                                            text = stringResource(tile.shortTitleRes).lowercase(),
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = liveFg,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.align(Alignment.BottomStart),
                                        )
                                    }
                                } else {
                                    val tileDecor =
                                        when (navChrome) {
                                            NavChrome.LIQUID_GLASS -> {
                                                Modifier.themedLiquidGlass(
                                                    cornerRadius = 20.dp,
                                                    alpha = 0.76f,
                                                    refractionStrength = 0.85f,
                                                )
                                            }

                                            NavChrome.WINAMP_CLASSIC, NavChrome.WIN95_CLASSIC -> {
                                                Modifier.bevel3DFrame(
                                                    raised = true,
                                                    thickness = 1.5.dp,
                                                )
                                            }

                                            NavChrome.FRUTIGER_AERO -> {
                                                Modifier.frutigerAeroGloss(
                                                    cornerRadius = 12.dp,
                                                    tint = cs.surfaceContainerHigh,
                                                )
                                            }

                                            else -> {
                                                Modifier
                                            }
                                        }
                                    Surface(
                                        shape = tileShape,
                                        color = tileSurfaceColor,
                                        border = cardBorder,
                                        modifier =
                                        Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = 68.dp)
                                            .then(tileDecor)
                                            .clip(tileShape)
                                            .clickable(role = Role.Button) { openItem(tile) }
                                            .testTag("more_item_${tile.name.lowercase()}"),
                                    ) {
                                        Row(
                                            modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(36.dp)
                                                    .clip(
                                                        when (navChrome) {
                                                            NavChrome.LIQUID_GLASS, NavChrome.M3_EXPRESSIVE -> MaterialTheme.shapes.medium
                                                            NavChrome.WINAMP_CLASSIC, NavChrome.WIN95_CLASSIC -> RectangleShape
                                                            else -> MaterialTheme.shapes.small
                                                        },
                                                    )
                                                    .background(
                                                        if (navChrome == NavChrome.PIP_BOY) {
                                                            cs.primary.copy(alpha = 0.16f)
                                                        } else {
                                                            cs.primaryContainer.copy(alpha = 0.72f)
                                                        },
                                                    ),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(
                                                    imageVector = tile.icon,
                                                    contentDescription = null,
                                                    tint =
                                                    if (navChrome ==
                                                        NavChrome.PIP_BOY
                                                    ) {
                                                        cs.primary
                                                    } else {
                                                        cs.onPrimaryContainer
                                                    },
                                                    modifier = Modifier.size(20.dp),
                                                )
                                            }
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text =
                                                    SettingsThemeStyle.formatTitle(
                                                        stringResource(tile.shortTitleRes),
                                                        layout,
                                                    ),
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    text = stringResource(tile.subtitleRes),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = cs.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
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

            MoreSection.entries.forEach { section ->
                val sectionItems = MoreScreen.entries.filter { it.section == section }
                item(key = "section_${section.name}") {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ThemedSectionTitle(stringResource(section.titleRes))
                        Surface(
                            shape = sectionShape,
                            color = sectionSurfaceColor,
                            border = cardBorder,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                sectionItems.forEachIndexed { idx, m ->
                                    Row(
                                        modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 56.dp)
                                            .clickable(role = Role.Button) { openItem(m) }
                                            .padding(horizontal = 14.dp, vertical = 10.dp)
                                            .testTag("more_item_${m.name.lowercase()}"),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Icon(
                                            imageVector = m.icon,
                                            contentDescription = null,
                                            tint = cs.primary,
                                            modifier = Modifier.size(22.dp),
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = stringResource(m.labelRes),
                                                style = MaterialTheme.typography.bodyLarge,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            val sub = stringResource(m.subtitleRes)
                                            if (sub.isNotBlank()) {
                                                Text(
                                                    text = sub,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = cs.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                        if (m == MoreScreen.NOTICES && unreadNotifications > 0) {
                                            val badgeLabel =
                                                if (unreadNotifications > 99) "99+" else unreadNotifications.toString()
                                            Surface(
                                                shape = CircleShape,
                                                color = cs.primaryContainer,
                                                contentColor = cs.onPrimaryContainer,
                                                modifier = Modifier.testTag("more_item_notices_badge"),
                                            ) {
                                                Text(
                                                    text = badgeLabel,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1,
                                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                        if (m == MoreScreen.GROUPS && unreadGroupNotices > 0) {
                                            val badgeLabel =
                                                if (unreadGroupNotices > 99) "99+" else unreadGroupNotices.toString()
                                            Surface(
                                                shape = CircleShape,
                                                color = cs.primaryContainer,
                                                contentColor = cs.onPrimaryContainer,
                                                modifier = Modifier.testTag("more_item_groups_badge"),
                                            ) {
                                                Text(
                                                    text = badgeLabel,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1,
                                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                            contentDescription = null,
                                            tint = cs.onSurfaceVariant.copy(alpha = 0.7f),
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                    if (idx < sectionItems.lastIndex) {
                                        HorizontalDivider(
                                            color = cs.outlineVariant.copy(alpha = 0.55f),
                                            modifier = Modifier.padding(start = 48.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return
    }
    PredictiveBackContentHost(
        enabled = true,
        onBack = navigateBack,
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ThemedIconButton(
                    onClick = navigateBack,
                    modifier =
                    Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("more_back_button"),
                ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Text(stringResource(s.labelRes), style = MaterialTheme.typography.titleMedium)
                if (returnDestination != null && routeStack.size == 1) {
                    Spacer(Modifier.weight(1f))
                    ThemedChip(
                        onClick = navigateBack,
                        label = {
                            Text(
                                stringResource(R.string.shell_more_return_to_tab, stringResource(returnDestination.labelRes)),
                            )
                        },
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("more_return_tab_chip"),
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            when (s) {
                MoreScreen.GRID_SEARCH -> GridSearchScreen(host)

                MoreScreen.OUTFITS -> OutfitsAppearanceScreen(host)

                MoreScreen.INVENTORY -> InventoryScreen(host)

                MoreScreen.ASSET_UPLOAD -> AssetUploadScreen(host)

                MoreScreen.GESTURES -> GesturesScreen(host)

                MoreScreen.AREA_SEARCH -> Box(Modifier.fillMaxSize().padding(12.dp)) { AreaSearchPanel(host = host) }

                MoreScreen.GROUPS -> GroupsScreen(host)

                MoreScreen.CONTROLS -> ControlsSettingsScreen(host)

                MoreScreen.PROFILE -> ProfileScreen(host)

                MoreScreen.NOTICES -> {
                    LaunchedEffect(Unit) {
                        host.openNotificationDrawer()
                        navigateBack()
                    }
                }

                MoreScreen.PARCEL -> ParcelAdminScreen(host)

                MoreScreen.TRANSACTIONS -> TransactionsScreen(host)

                MoreScreen.PLACES -> {
                    LaunchedEffect(Unit) {
                        host.openPlacesDrawer(PlacesTab.FAVORITES)
                        navigateBack()
                    }
                }

                MoreScreen.TELEPORT -> {
                    LaunchedEffect(Unit) {
                        host.openPlacesDrawer(PlacesTab.LANDMARKS)
                        navigateBack()
                    }
                }

                MoreScreen.DESTINATIONS -> {
                    LaunchedEffect(Unit) {
                        host.openPlacesDrawer(PlacesTab.DESTINATIONS)
                        navigateBack()
                    }
                }

                MoreScreen.SOUND -> SoundScreen(host)

                MoreScreen.BLOCKED -> BlockedListScreen(host)

                MoreScreen.ASSET_BLACKLIST -> AssetBlacklistScreen(host)

                MoreScreen.CALENDAR -> CalendarScreen(host = host)

                MoreScreen.SETTINGS -> SettingsScreen(
                    host = host,
                    onOpenControls = { openRoute(MoreScreen.CONTROLS, pushCurrent = true) },
                    onOpenBugReports = { openRoute(MoreScreen.DIAGNOSTICS, pushCurrent = true) },
                    onOpenDeveloperSettings = { openRoute(MoreScreen.DEVELOPER_SETTINGS, pushCurrent = true) },
                    onOpenSoundNotifications = { openRoute(MoreScreen.SOUND, pushCurrent = true) },
                )

                MoreScreen.CACHE -> CacheScreen(host)

                MoreScreen.DEVELOPER_SETTINGS -> DeveloperSettingsScreen(
                    host = host,
                    onOpenBugReports = { openRoute(MoreScreen.DIAGNOSTICS, pushCurrent = true) },
                    onOpenMcpAgent = { openRoute(MoreScreen.MCP_AGENT, pushCurrent = true) },
                    onOpenOfflineGrid = { openRoute(MoreScreen.OFFLINE_GRID, pushCurrent = true) },
                    onOpenGridConsole = { openRoute(MoreScreen.GRID_CONSOLE, pushCurrent = true) },
                )

                MoreScreen.MCP_AGENT -> McpControlCenterScreen(host)

                MoreScreen.DIAGNOSTICS -> DiagnosticsScreen(host)

                MoreScreen.HELP_GRID_STATUS -> HelpAndGridStatusScreen(
                    host = host,
                    onOpenDiagnostics = { openRoute(MoreScreen.DIAGNOSTICS, pushCurrent = true) },
                )

                MoreScreen.REPORT_ABUSE -> {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.report_abuse_subtitle),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        ThemedButton(
                            onClick = { host.openAbuseReport() },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("more_open_report_abuse_btn"),
                        ) {
                            Icon(Icons.Filled.Flag, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.report_abuse_title))
                        }
                    }
                }

                MoreScreen.OFFLINE_GRID -> OfflineGridScreen(host = host)

                MoreScreen.GRID_CONSOLE -> GridConsoleScreen(host)
            }
        }
    }
}

@Composable
internal fun DestinationsGuideScreen(
    host: ViewerHost,
    onOpenGridSearch: () -> Unit,
    onOpenTeleport: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val activeGrid by host.activeGrid.collectAsState()
    val sessionState by host.session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val destinationsUrl = remember(activeGrid) {
        PlacesUiLogic.destinationsUrlForGrid(activeGrid)
    }
    var reloadNonce by remember { mutableIntStateOf(0) }

    if (destinationsUrl.isBlank()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp)
                .testTag("more_destinations_empty_state"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ThemedToolPanel(
                title = stringResource(R.string.dest_guide_empty_title),
                subtitle = activeGrid.label,
                accentColor = cs.primary,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.dest_guide_empty_body, activeGrid.label),
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedButton(
                        onClick = onOpenGridSearch,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("destinations_empty_open_search"),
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
                        onClick = onOpenTeleport,
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("destinations_empty_open_teleport"),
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
        }
        return
    }

    val webController = rememberSlurlWebViewController()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("more_destinations_screen"),
    ) {
        if (!isConnected) {
            SimulatorReconnectingBanner(
                testTag = "destinations_reconnecting_banner",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Public,
                contentDescription = null,
                tint = cs.primary,
                modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = activeGrid.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.world_places_destinations_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ThemedIconButton(
                onClick = { webController.goBack() },
                enabled = webController.canGoBack,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("more_destinations_back"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.shell_slurl_webview_back_cd),
                    tint = if (webController.canGoBack) {
                        cs.onSurfaceVariant
                    } else {
                        cs.onSurfaceVariant.copy(alpha = 0.38f)
                    },
                )
            }
            ThemedIconButton(
                onClick = { reloadNonce++ },
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("more_destinations_reload"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = stringResource(R.string.world_places_destinations_reload_cd),
                    tint = cs.onSurfaceVariant,
                )
            }
        }
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
        SlurlWebView(
            url = destinationsUrl,
            reloadKey = "more-destinations-${activeGrid.key}-$reloadNonce",
            gridCacheKey = GridCacheKey.fromGrid(activeGrid),
            webViewStorage = host.webViewStorage,
            controller = webController,
            contentDescription = stringResource(
                R.string.shell_grid_destinations_webview_cd,
                activeGrid.label,
            ),
            onSlurlSelected = { dest ->
                host.pendingTeleportPrompt.value = dest
            },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag("more_destinations_webview"),
        )
    }
}

@Composable
private fun DiagnosticsScreen(host: ViewerHost) {
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeGridProfile = subViewSelections[ScreenSubViewRegistry.SCREEN_DIAGNOSTICS] ?: "agni"
    DiagnosticsAndBugReportsContent(host = host, gridProfileFilter = activeGridProfile)
}

/**
 * Standalone Cache & Storage management screen mapped to canonical route `CACHE`
 * (`ScreenSubViewRegistry.SCREEN_CACHE`), reusing [storageAndCacheSettingsItems].
 */
@Composable
fun CacheScreen(
    host: ViewerHost,
    modifier: Modifier = Modifier,
) {
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_CACHE] ?: "prefs"
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("cache_screen"),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "cache_subview_marker") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cache_subview_$activeSubView"),
            ) {
                if (activeSubView == "prefs") {
                    ThemedSectionTitle(stringResource(R.string.more_cache_subtitle))
                } else {
                    ThemedSectionTitle(stringResource(R.string.more_cache_label))
                }
            }
        }
        storageAndCacheSettingsItems(host)
    }
}
