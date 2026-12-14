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
import androidx.compose.material.icons.filled.MarkEmailRead
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import app.linkpoint.core.model.AvatarPickSummary
import app.linkpoint.core.model.AvatarProfile
import app.linkpoint.core.model.DisplayNameFormat
import app.linkpoint.core.model.MuteEntry
import app.linkpoint.core.model.MuteFlags
import app.linkpoint.core.model.MuteListCodec
import app.linkpoint.core.model.MuteType
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationStatus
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
        val restoredTab: Tab?,
    )

    fun <T : Enum<T>> push(stack: List<T>, route: T): List<T> = if (stack.lastOrNull() == route) stack else stack + route

    fun <T : Enum<T>> stepBack(
        stack: List<T>,
        returnTab: Tab?,
    ): Step<T> = when {
        stack.isEmpty() -> Step(emptyList(), null)
        stack.size == 1 -> Step(emptyList(), returnTab)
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
        isQuickTile = true,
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
        section = MoreSection.AVATAR_CREATION,
    ),
    AREA_SEARCH(
        labelRes = R.string.more_area_search_label,
        subtitleRes = R.string.more_area_search_subtitle,
        icon = Icons.Filled.Radar,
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
    TELEPORT(
        labelRes = R.string.more_teleport_label,
        subtitleRes = R.string.more_teleport_subtitle,
        icon = Icons.Filled.Explore,
        section = MoreSection.WORLD_SOCIAL,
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
        section = MoreSection.VIEWER_SYSTEM,
    ),
    SETTINGS(
        labelRes = R.string.more_settings_label,
        subtitleRes = R.string.more_settings_subtitle,
        icon = Icons.Filled.Settings,
        section = MoreSection.VIEWER_SYSTEM,
    ),
    CACHE(
        labelRes = R.string.more_cache_label,
        subtitleRes = R.string.more_cache_subtitle,
        icon = Icons.Filled.Storage,
        section = MoreSection.VIEWER_SYSTEM,
    ),
    DIAGNOSTICS(
        labelRes = R.string.more_diagnostics_label,
        subtitleRes = R.string.more_diagnostics_subtitle,
        icon = Icons.Filled.BugReport,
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
        section = MoreSection.VIEWER_SYSTEM,
    ),
    GRID_CONSOLE(
        labelRes = R.string.more_grid_console_label,
        subtitleRes = R.string.more_grid_console_subtitle,
        icon = Icons.Filled.Terminal,
        section = MoreSection.VIEWER_SYSTEM,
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
    returnTab: Tab? = null,
    onReturnToTab: (Tab) -> Unit = {},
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
                backStack = MoreRouteStack.encode(listOf(target))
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
        val step = MoreRouteStack.stepBack(routeStack, returnTab)
        backStack = MoreRouteStack.encode(step.stack)
        step.restoredTab?.let(onReturnToTab)
    }
    if (s == null) {
        val cs = MaterialTheme.colorScheme
        val layout = LocalLinkpointLayout.current
        val look = LocalLinkpointLook.current
        val navChrome = layout.navChrome
        val presence by host.session.presenceConfig.collectAsState()
        val quickTiles = remember { MoreScreen.entries.filter { it.isQuickTile } }
        val openItem: (MoreScreen) -> Unit = { target ->
            if (target == MoreScreen.REPORT_ABUSE) {
                host.openAbuseReport()
            } else {
                openRoute(target)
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
            modifier = Modifier.fillMaxSize(),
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
                IconButton(
                    onClick = navigateBack,
                    modifier =
                    Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("more_back_button"),
                ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Text(stringResource(s.labelRes), style = MaterialTheme.typography.titleMedium)
                if (returnTab != null && routeStack.size == 1) {
                    Spacer(Modifier.weight(1f))
                    ThemedChip(
                        onClick = navigateBack,
                        label = {
                            Text(
                                stringResource(R.string.shell_more_return_to_tab, stringResource(returnTab.labelRes)),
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

                MoreScreen.CONTROLS -> ControlsSettingsScreen(host)

                MoreScreen.PROFILE -> ProfileScreen(host)

                MoreScreen.NOTICES -> NoticesScreen(host)

                MoreScreen.PARCEL -> ParcelAdminScreen(host)

                MoreScreen.TRANSACTIONS -> TransactionsScreen(host)

                MoreScreen.TELEPORT -> TeleportScreen(host)

                MoreScreen.SOUND -> SoundScreen(host)

                MoreScreen.BLOCKED -> BlockedListScreen(host)

                MoreScreen.ASSET_BLACKLIST -> AssetBlacklistScreen(host)

                MoreScreen.CALENDAR -> CalendarScreen()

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
internal fun ContactsScreen(host: ViewerHost) {
    val contacts by host.contacts.collectAsState()
    var editing by remember { mutableStateOf<Contact?>(null) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val hostSnack = LocalSnackbarHostState.current
    val fallbackSnack = remember { SnackbarHostState() }
    val snack = hostSnack ?: fallbackSnack

    Box(Modifier.fillMaxSize()) {
        val e = editing
        when {
            e != null -> {
                ContactEditor(e, onSave = {
                    host.saveContact(it)
                    editing = null
                }, onCancel = { editing = null })
            }

            contacts.isEmpty() -> {
                LinkpointStateBlock(
                    message = "Save friends from the People tab to keep them here.",
                    modifier = Modifier.fillMaxSize(),
                )
            }

            else -> {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(contacts.sortedBy { it.name.lowercase() }, key = { it.id }) { c ->
                        val contactUuid = remember(c.id) { runCatching { java.util.UUID.fromString(c.id) }.getOrNull() }
                        SafeListItem(
                            headlineContent = {
                                Text(c.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            supportingContent = {
                                Text(
                                    text =
                                    listOf(
                                        c.note.takeIf { it.isNotBlank() },
                                        c.links.joinToString(", ") { it.label }.takeIf { it.isNotBlank() },
                                    ).filterNotNull().joinToString(" · ").ifBlank { "No note or links" },
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            trailingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (contactUuid != null) {
                                        IconButton(
                                            onClick = { host.imTarget.value = contactUuid to c.name },
                                            modifier =
                                            Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .testTag("contact_im_${c.id}"),
                                        ) {
                                            Icon(
                                                Icons.AutoMirrored.Filled.Chat,
                                                contentDescription = "Send IM to ${c.name}",
                                            )
                                        }
                                        IconButton(
                                            onClick = { host.openProfile(contactUuid, c.name) },
                                            modifier =
                                            Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .testTag("contact_open_profile_${c.id}"),
                                        ) {
                                            Icon(Icons.Filled.Person, contentDescription = "Open profile for ${c.name}")
                                        }
                                    }
                                    IconButton(
                                        onClick = {
                                            val removed = c
                                            host.deleteContact(removed.id)
                                            val msg =
                                                ctx.getString(
                                                    R.string.shell_more_contact_deleted_undo,
                                                    removed.name,
                                                )
                                            val undoLabel = ctx.getString(R.string.shell_undo_action)
                                            scope.launch {
                                                showUndoSnackbar(snack, msg, undoLabel) {
                                                    host.saveContact(removed)
                                                }
                                            }
                                        },
                                        modifier =
                                        Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag("contact_delete_${c.id}"),
                                    ) { Icon(Icons.Filled.Delete, "Delete") }
                                }
                            },
                            modifier = Modifier.clickable(role = Role.Button) { editing = c },
                        )
                        Row(
                            Modifier.padding(start = 16.dp, bottom = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            for (l in c.links.filter { it.url != null }) {
                                ThemedChip(onClick = {
                                    // Only validated http(s) links are ever stored, so this cannot open anything else.
                                    ctx.startActivity(
                                        Intent(
                                            Intent.ACTION_VIEW,
                                            checkNotNull(l.url).toUri(),
                                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }, label = { Text(l.label) })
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
}

@Composable
private fun ContactEditor(
    c: Contact,
    onSave: (Contact) -> Unit,
    onCancel: () -> Unit,
) {
    var note by remember { mutableStateOf(c.note) }
    var links by remember { mutableStateOf(c.links) }
    var service by remember { mutableStateOf(LinkService.TELEGRAM) }
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(c.name, style = MaterialTheme.typography.titleLarge)
        ThemedTextField(note, {
            note = it.take(Contacts.MAX_NOTE)
        }, label = { Text(stringResource(R.string.shell_more_note)) }, modifier = Modifier.fillMaxWidth())
        Text(stringResource(R.string.shell_more_links), style = MaterialTheme.typography.labelLarge)
        for (l in links) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${l.service.name.lowercase()}: ${l.label}", Modifier.weight(1f))
                ThemedButton({ links = links - l }, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.shell_more_remove)) }
            }
        }
        Row(
            modifier = Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (s in LinkService.entries) {
                ThemedChip(selected = service == s, onClick = {
                    service = s
                }, label = { Text(s.name.lowercase()) })
            }
        }
        ThemedTextField(
            value = input,
            onValueChange = {
                input = it
                error = null
            },
            label = { Text(stringResource(R.string.shell_more_username_id_or_address)) },
            singleLine = true,
            isError = error != null,
            errorMessage = error,
            supportingText = {
                error?.let {
                    Text(it, modifier = Modifier.linkpointPoliteStatus())
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        ThemedButton({
            when (val r = Contacts.normalizeLink(service, input)) {
                is LinkResult.Ok -> {
                    links = links.filter { it.service != service } + r.link
                    input = ""
                }

                is LinkResult.Error -> error = r.message
            }
        }, variant = ThemedButtonVariant.OUTLINED) { Text(stringResource(R.string.shell_more_add_link)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ThemedButton({
                onSave(c.copy(note = note, links = links, updatedAt = System.currentTimeMillis()))
            }) { Text(stringResource(R.string.shell_bug_report_save)) }
            ThemedButton(
                onCancel,
                variant = ThemedButtonVariant.TEXT,
            ) { Text(stringResource(R.string.shell_login_cancel)) }
        }
    }
}

internal data class CalendarFormValidation(
    val titleError: String? = null,
    val startError: String? = null,
    val minutesError: String? = null,
    val startAt: java.time.Instant? = null,
    val durationMinutes: Long? = null,
) {
    val isValid: Boolean
        get() =
            titleError == null && startError == null && minutesError == null &&
                startAt != null && durationMinutes != null
}

internal fun validateCalendarForm(
    title: String,
    start: String,
    minutes: String,
    zoneId: ZoneId = ZoneId.systemDefault(),
): CalendarFormValidation {
    val titleError = if (title.isBlank()) "Enter an event title." else null
    var startError: String? = null
    val startAt =
        if (start.isBlank()) {
            startError = "Use the form 2026-11-05 19:30."
            null
        } else {
            try {
                LocalDateTime.parse(start.trim().replace(' ', 'T')).atZone(zoneId).toInstant()
            } catch (_: DateTimeParseException) {
                startError = "Use the form 2026-11-05 19:30."
                null
            }
        }
    val duration = minutes.toLongOrNull()?.takeIf { it > 0 }
    val minutesError = if (duration == null) "Enter a length in minutes." else null
    return CalendarFormValidation(
        titleError = titleError,
        startError = startError,
        minutesError = minutesError,
        startAt = startAt,
        durationMinutes = duration,
    )
}

@Composable
private fun CalendarScreen() {
    val ctx = LocalContext.current
    var title by remember { mutableStateOf("") }
    var where by remember { mutableStateOf("") }
    var details by remember { mutableStateOf("") }
    var start by remember { mutableStateOf("") }
    var minutes by remember { mutableStateOf("60") }
    var titleError by remember { mutableStateOf<String?>(null) }
    var startError by remember { mutableStateOf<String?>(null) }
    var minutesError by remember { mutableStateOf<String?>(null) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(stringResource(R.string.shell_more_turn_an_event_you_read), style = MaterialTheme.typography.bodyMedium)
        ThemedTextField(
            value = title,
            onValueChange = {
                title = it
                titleError = null
            },
            label = { Text(stringResource(R.string.shell_more_title)) },
            isError = titleError != null,
            supportingText = titleError?.let { err -> { Text(err) } },
            singleLine = true,
            modifier =
            Modifier
                .fillMaxWidth()
                .linkpointFieldError(titleError)
                .testTag("calendar_title_input"),
        )
        ThemedTextField(
            value = start,
            onValueChange = {
                start = it
                startError = null
            },
            label = { Text(stringResource(R.string.shell_more_start_local_e_g_2026)) },
            isError = startError != null,
            supportingText = startError?.let { err -> { Text(err) } },
            singleLine = true,
            modifier =
            Modifier
                .fillMaxWidth()
                .linkpointFieldError(startError)
                .testTag("calendar_start_input"),
        )
        ThemedTextField(
            value = minutes,
            onValueChange = {
                minutes = it.filter(Char::isDigit).take(4)
                minutesError = null
            },
            label = { Text(stringResource(R.string.shell_more_length_in_minutes)) },
            isError = minutesError != null,
            supportingText = minutesError?.let { err -> { Text(err) } },
            singleLine = true,
            modifier =
            Modifier
                .fillMaxWidth()
                .linkpointFieldError(minutesError)
                .testTag("calendar_minutes_input"),
        )
        ThemedTextField(where, {
            where = it
        }, label = {
            Text(stringResource(R.string.shell_more_where_region_slurl))
        }, singleLine = true, modifier = Modifier.fillMaxWidth())
        ThemedTextField(details, {
            details = it
        }, label = { Text(stringResource(R.string.shell_bug_report_details)) }, modifier = Modifier.fillMaxWidth())
        ThemedButton(onClick = {
            val validation = validateCalendarForm(title = title, start = start, minutes = minutes)
            titleError = validation.titleError
            startError = validation.startError
            minutesError = validation.minutesError
            val startAt = validation.startAt
            val len = validation.durationMinutes
            if (validation.isValid && startAt != null && len != null) {
                val ics =
                    Ics.build(
                        IcsEvent(
                            java.util.UUID
                                .randomUUID()
                                .toString() + "@linkpoint",
                            title.trim(),
                            startAt,
                            startAt.plusSeconds(len * 60),
                            details.ifBlank { null },
                            where.ifBlank { null },
                            reminders = listOf(15),
                        ),
                    )
                shareCalendarIcs(ctx, Ics.fileName(title), ics)
            }
        }) { Text(stringResource(R.string.shell_more_create_and_share_ics)) }
    }
}

internal fun shareCalendarIcs(
    ctx: Context,
    name: String,
    ics: String,
) {
    val dir = File(ctx.cacheDir, "shared").apply { mkdirs() }
    val file = File(dir, name).apply { writeText(ics) }
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
    ctx.startActivity(
        Intent
            .createChooser(
                Intent(
                    Intent.ACTION_SEND,
                ).setType(
                    "text/calendar",
                ).putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                "Save event",
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

@Composable
internal fun SettingsScreen(
    host: ViewerHost,
    onOpenControls: () -> Unit = {},
    onOpenBugReports: () -> Unit = {},
    onOpenDeveloperSettings: () -> Unit = {},
    onOpenSoundNotifications: () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val activeLayout = LocalLinkpointLayout.current
    val currentPalette by host.palette.collectAsState()
    val currentLayout by host.layout.collectAsState()
    val activePalette = Palettes.byKey(currentPalette)
    val activeGroup = activePalette.family()

    val skyIbl by host.dynamicSkyIbl.collectAsState()
    val shadowDetail by host.shadowDetail.collectAsState()
    val shadowScale by host.shadowResolutionScale.collectAsState()
    val gpuSkinning by host.gpuSkinningEnabled.collectAsState()
    val glowOn by host.glowOn.collectAsState()
    val antiAliasingMode by host.antiAliasingMode.collectAsState()
    val ssaoQuality by host.ssaoQuality.collectAsState()
    val ssrEnabled by host.ssrEnabled.collectAsState()
    val bounceLightLevel by host.bounceLightLevel.collectAsState()
    val adaptiveExposure by host.adaptiveExposure.collectAsState()
    val drawDistanceMeters by host.drawDistanceMeters.collectAsState()
    val maxDrawnObjects by host.maxDrawnObjects.collectAsState()
    val lodFactor by host.lodFactor.collectAsState()
    val dynamicResolution by host.dynamicResolutionEnabled.collectAsState()
    val batterySaver by host.batterySaverEnabled.collectAsState()
    val vramBudgetMb by host.vramBudgetMb.collectAsState()
    val maxArc by host.maxAvatarComplexity.collectAsState()
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaOwnerVerificationMode by host.rlvaOwnerVerificationMode.collectAsState()
    val rlvaTrustedOwners by host.rlvaTrustedOwners.collectAsState()
    val rlvaRestrictions by host.session.rlvaRestrictions.collectAsState()
    val lovenseConfig by host.lovenseConfig.collectAsState()
    val lovenseStatus by host.lovenseStatus.collectAsState()
    val lovenseScope = rememberCoroutineScope()
    var lovenseHostText by rememberSaveable(lovenseConfig.host) { mutableStateOf(lovenseConfig.host) }
    var lovenseHttpPortText by rememberSaveable(lovenseConfig.httpPort) {
        mutableStateOf(lovenseConfig.httpPort.toString())
    }
    var lovenseHttpsPortText by rememberSaveable(lovenseConfig.httpsPort) {
        mutableStateOf(lovenseConfig.httpsPort.toString())
    }
    var lovenseFeedback by remember { mutableStateOf<String?>(null) }
    var lovenseBusy by remember { mutableStateOf(false) }
    var showLovenseControl by remember { mutableStateOf(false) }
    val hapticsEnabled by host.hapticFeedbackEnabled.collectAsState()
    val reduceMotionEnabled by host.reduceMotionEnabled.collectAsState()
    val autoSendDictatedChat by host.autoSendDictatedChat.collectAsState()
    val autoCapture by host.bugReporter.autoCaptureEnabled.collectAsState()
    val autoSaveDownloads by host.bugReporter.autoSaveToDownloadsEnabled.collectAsState()
    val developerMode by host.developerModeEnabled.collectAsState()
    val performanceMonitor by host.performanceMonitorEnabled.collectAsState()
    val reportCount by host.bugReporter.reports.collectAsState()
    val settingsView = LocalView.current
    var showRlvaAudit by remember { mutableStateOf(false) }
    var rlvaTrustedOwnerInput by rememberSaveable { mutableStateOf("") }
    var rlvaTrustedOwnerInvalid by remember { mutableStateOf(false) }

    val graphicsLabel =
        remember(
            drawDistanceMeters,
            maxDrawnObjects,
            lodFactor,
            dynamicResolution,
            shadowDetail,
            shadowScale,
            glowOn,
            bounceLightLevel,
            adaptiveExposure,
            skyIbl,
            gpuSkinning,
            vramBudgetMb,
            maxArc,
            antiAliasingMode,
            ssaoQuality,
            ssrEnabled,
            batterySaver,
        ) {
            val snap =
                GraphicsQualitySnapshot(
                    drawDistanceMeters = drawDistanceMeters,
                    maxDrawnObjects = maxDrawnObjects,
                    lodFactor = lodFactor,
                    dynamicResolutionEnabled = dynamicResolution,
                    shadowDetail = shadowDetail,
                    shadowResolutionScale = shadowScale,
                    glowOn = glowOn,
                    bounceLightLevel = bounceLightLevel,
                    adaptiveExposure = adaptiveExposure,
                    dynamicSkyIbl = skyIbl,
                    gpuSkinningEnabled = gpuSkinning,
                    vramBudgetMb = vramBudgetMb,
                    maxAvatarComplexity = maxArc,
                    antiAliasingMode = antiAliasingMode,
                    ssaoQuality = ssaoQuality,
                    ssrEnabled = ssrEnabled,
                )
            val base =
                WorldRenderOptimization.matchingPreset(snap)?.label
                    ?: "Custom (~${GraphicsPreset.byLevel(WorldRenderOptimization.nearestPresetLevel(snap)).label})"
            if (batterySaver) "$base · 30 FPS Eco" else base
        }

    val listGap = SettingsThemeStyle.listSpacing(activeLayout)
    val buttonShape = SettingsThemeStyle.buttonShape(activeLayout)
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_SETTINGS] ?: "prefs"
    val settingsListState = rememberLazyListState()
    val pendingScrollTargetKey by host.openSettingsTargetKey.collectAsState()
    LaunchedEffect(pendingScrollTargetKey) {
        val targetKey = pendingScrollTargetKey ?: return@LaunchedEffect
        if (activeSubView != "prefs") {
            host.subViews.select(ScreenSubViewRegistry.SCREEN_SETTINGS, "prefs")
        }
        val targetIndex =
            when (targetKey) {
                SETTINGS_NOTIFICATIONS_PANEL_KEY -> 4
                SETTINGS_CONNECTION_PANEL_KEY -> 5
                else -> -1
            }
        if (targetIndex >= 0) {
            settingsListState.animateScrollToItem(targetIndex)
        }
        host.openSettingsTargetKey.value = null
    }

    Box(
        modifier =
        Modifier
            .fillMaxSize()
            .background(cs.background)
            .testTag("settings_screen_root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            state = settingsListState,
            modifier =
            Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .testTag(if (activeSubView == "cache") "settings_cache_section" else "settings_prefs_section"),
            contentPadding = PaddingValues(activeLayout.spacingUnit + 4.dp),
            verticalArrangement = Arrangement.spacedBy(listGap),
        ) {
            if (activeSubView == "cache") {
                storageAndCacheSettingsItems(host)
            } else {
                item(key = "settings_brand_header") {
                    SettingsHeroBanner(
                        host = host,
                        palette = activePalette,
                        layout = activeLayout,
                        activeGraphicsLabel = graphicsLabel,
                    )
                }
                item(key = "settings_appearance_panel") {
                    val crtEnabled by host.crtEffectsEnabled.collectAsState()
                    var showAppearanceStudio by rememberSaveable { mutableStateOf(false) }
                    AppearanceStudioLauncherCard(
                        currentLayoutKey = currentLayout,
                        currentPaletteKey = currentPalette,
                        crtEffectsEnabled = crtEnabled,
                        onOpenStudio = { showAppearanceStudio = true },
                    )
                    if (showAppearanceStudio) {
                        AppearanceBottomSheet(host = host, onDismiss = { showAppearanceStudio = false })
                    }
                }
                item(key = "settings_language_panel") {
                    val appLanguageTag by host.appLanguageTag.collectAsState()
                    var showLanguagePicker by rememberSaveable { mutableStateOf(false) }
                    val activeLanguageSummary = if (appLanguageTag.isBlank()) {
                        stringResource(
                            R.string.settings_language_system_default_summary,
                            app.linkpoint.viewer.locale.AppLanguages.systemDefaultNativeName(),
                        )
                    } else {
                        app.linkpoint.viewer.locale.AppLanguages.resolveActive(appLanguageTag).nativeName
                    }
                    ThemedToolPanel(
                        title = stringResource(R.string.settings_language_title),
                        subtitle = activeLanguageSummary,
                        accentColor = SettingsThemeStyle.sectionAccent(SettingsSectionRole.APPEARANCE, activeGroup, cs, lp),
                        modifier = Modifier.testTag("settings_language_panel"),
                    ) {
                        ThemedButton(
                            onClick = { showLanguagePicker = true },
                            variant = ThemedButtonVariant.TONAL,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("settings_language_picker_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Language,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.settings_language_change_action))
                        }
                    }
                    if (showLanguagePicker) {
                        LanguagePickerSheet(host = host, onDismiss = { showLanguagePicker = false })
                    }
                }
                item(key = "settings_display_name_panel") {
                    val displayNameFormat by host.session.displayNameFormat.collectAsState()
                    val currentFormatLabel =
                        stringResource(
                            when (displayNameFormat) {
                                DisplayNameFormat.DISPLAY_NAME_ONLY -> {
                                    R.string.social_display_name_format_display_only
                                }

                                DisplayNameFormat.DISPLAY_NAME_WITH_USERNAME -> {
                                    R.string.social_display_name_format_display_and_username
                                }

                                DisplayNameFormat.LEGACY_ONLY -> {
                                    R.string.social_display_name_format_legacy_only
                                }
                            },
                        )
                    ThemedToolPanel(
                        title = stringResource(R.string.social_display_name_format_title),
                        subtitle = currentFormatLabel,
                        accentColor = SettingsThemeStyle.sectionAccent(SettingsSectionRole.APPEARANCE, activeGroup, cs, lp),
                        modifier = Modifier.testTag("settings_display_name_panel"),
                    ) {
                        val options =
                            listOf(
                                DisplayNameFormat.DISPLAY_NAME_WITH_USERNAME to
                                    R.string.social_display_name_format_display_and_username,
                                DisplayNameFormat.DISPLAY_NAME_ONLY to R.string.social_display_name_format_display_only,
                                DisplayNameFormat.LEGACY_ONLY to R.string.social_display_name_format_legacy_only,
                            )
                        for ((fmt, labelRes) in options) {
                            ThemedRadioRow(
                                title = stringResource(labelRes),
                                selected = displayNameFormat == fmt,
                                onClick = { host.setDisplayNameFormat(fmt) },
                                modifier = Modifier.testTag("settings_display_name_format_${fmt.name.lowercase()}"),
                            )
                        }
                    }
                }
                item(key = SETTINGS_NOTIFICATIONS_PANEL_KEY) {
                    NotificationsSettingsPanel(
                        host = host,
                        presetGroup = activeGroup,
                        onOpenSoundNotifications = onOpenSoundNotifications,
                    )
                }
                item(key = SETTINGS_CONNECTION_PANEL_KEY) {
                    ConnectionSettingsPanel(
                        host = host,
                        presetGroup = activeGroup,
                    )
                }
                item(key = "settings_graphics_panel") {
                    GraphicsSettingsPanel(
                        host = host,
                        presetGroup = activeGroup,
                    )
                }
                item(key = "settings_controls_panel") {
                    val inputCfg by host.worldInput.config.collectAsState()
                    val connectedPads by host.worldInput.connectedGamepads.collectAsState()
                    val presetName = remember(inputCfg) { inputCfg.matchingGamepadPreset()?.label ?: "Custom" }
                    val jumpPad = KeyChord.gamepadButtonLabel(inputCfg.gamepadBindings[WorldAction.JUMP_FLY_UP] ?: 0)
                    val flyPad = KeyChord.gamepadButtonLabel(inputCfg.gamepadBindings[WorldAction.TOGGLE_FLY] ?: 0)

                    ThemedToolPanel(
                        title = "Controls & Input",
                        subtitle =
                        if (connectedPads.isNotEmpty()) {
                            "${connectedPads.first()} · $presetName Gamepad"
                        } else if (hapticsEnabled) {
                            "Tactile haptics active · $presetName SL Controls"
                        } else {
                            "Tactile haptics off · $presetName SL Controls"
                        },
                        accentColor =
                        SettingsThemeStyle.sectionAccent(
                            SettingsSectionRole.CONTROLS,
                            activeGroup,
                            cs,
                            lp,
                        ),
                    ) {
                        ThemedSwitchRow(
                            title = "Tactile Haptic Feedback",
                            summary =
                            if (hapticsEnabled) {
                                "Enabled — crisp touch feedback for 3D object picks, HUD taps, movement controls, and settings toggles (follows system haptic settings)"
                            } else {
                                "Disabled — no vibration feedback for 3D viewport or settings controls"
                            },
                            checked = hapticsEnabled,
                            onCheckedChange = { enabled ->
                                host.setHapticFeedbackEnabled(enabled)
                                if (enabled) {
                                    // Immediate confirmation pulse when re-enabling haptics
                                    LinkpointHaptics.performToggle(settingsView, checked = true, enabled = true)
                                }
                            },
                            modifier = Modifier.testTag("settings_haptics_toggle"),
                        )
                        ThemedSwitchRow(
                            title = stringResource(R.string.settings_reduce_motion),
                            summary =
                            stringResource(
                                if (reduceMotionEnabled) {
                                    R.string.settings_reduce_motion_enabled_summary
                                } else {
                                    R.string.settings_reduce_motion_disabled_summary
                                },
                            ),
                            checked = reduceMotionEnabled,
                            onCheckedChange = { enabled -> host.setReduceMotionEnabled(enabled) },
                            modifier = Modifier.testTag("settings_reduce_motion_toggle"),
                        )
                        ThemedSwitchRow(
                            title = stringResource(R.string.settings_auto_send_dictated_chat_title),
                            summary =
                            stringResource(
                                if (autoSendDictatedChat) {
                                    R.string.settings_auto_send_dictated_chat_summary_on
                                } else {
                                    R.string.settings_auto_send_dictated_chat_summary_off
                                },
                            ),
                            checked = autoSendDictatedChat,
                            onCheckedChange = { enabled -> host.setAutoSendDictatedChat(enabled) },
                            modifier = Modifier.testTag("settings_auto_send_dictated_chat_toggle"),
                        )
                        ThemedCard(
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = stringResource(R.string.shell_more_controller_l_stick_move_r, jumpPad, flyPad),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                        ThemedButton(
                            onClick = onOpenControls,
                            shape = buttonShape,
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("settings_open_controls"),
                            variant = ThemedButtonVariant.TONAL,
                        ) {
                            Icon(Icons.Filled.Gamepad, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.shell_more_visual_game_controller_key_mapping))
                        }
                    }
                }
                item(key = "settings_hud_overlay_layout_panel") {
                    val hudOverlayLayout by host.hudOverlayLayoutSettings.collectAsState()
                    ThemedToolPanel(
                        title = stringResource(R.string.hud_layout_section_title),
                        subtitle = stringResource(
                            R.string.hud_layout_panel_subtitle,
                            hudOverlayLayout.globalScalePercent,
                            hudOverlayLayout.horizontalPaddingPercent,
                            hudOverlayLayout.topPaddingPercent,
                            hudOverlayLayout.bottomPaddingPercent,
                        ),
                        accentColor = SettingsThemeStyle.sectionAccent(
                            SettingsSectionRole.CONTROLS,
                            activeGroup,
                            cs,
                            lp,
                        ),
                        modifier = Modifier.testTag("settings_hud_overlay_layout_panel"),
                    ) {
                        HudOverlayLayoutControls(
                            settings = hudOverlayLayout,
                            onGlobalScaleChange = host::setGlobalHudScale,
                            onHorizontalPaddingChange = host::setHudHorizontalPadding,
                            onTopPaddingChange = host::setHudTopPadding,
                            onBottomPaddingChange = host::setHudBottomPadding,
                            onSelectPreset = host::applyHudPaddingPreset,
                            onReset = host::resetHudOverlayLayoutSettings,
                            tagPrefix = "settings_hud_layout",
                            showSummary = true,
                        )
                    }
                }
                item(key = "settings_lovense_panel") {
                    ThemedToolPanel(
                        title = stringResource(R.string.settings_lovense_panel_title),
                        subtitle = when {
                            !lovenseConfig.enabled -> stringResource(R.string.settings_lovense_subtitle_disabled)

                            lovenseStatus.panicStopped -> stringResource(R.string.settings_lovense_subtitle_paused)

                            lovenseStatus.toys.isNotEmpty() -> pluralStringResource(
                                R.plurals.settings_lovense_subtitle_toys,
                                lovenseStatus.toys.size,
                                lovenseStatus.toys.size,
                                lovenseConfig.intensityCap,
                            )

                            else -> stringResource(
                                R.string.settings_lovense_subtitle_enabled,
                                lovenseConfig.host,
                                lovenseConfig.intensityCap,
                            )
                        },
                        accentColor = SettingsThemeStyle.sectionAccent(SettingsSectionRole.ADVANCED, activeGroup, cs, lp),
                    ) {
                        ThemedSwitchRow(
                            title = stringResource(R.string.settings_lovense_enable_title),
                            summary =
                            if (lovenseConfig.enabled) {
                                stringResource(R.string.settings_lovense_enable_summary_on)
                            } else {
                                stringResource(R.string.settings_lovense_enable_summary_off)
                            },
                            checked = lovenseConfig.enabled,
                            onCheckedChange = { host.setLovenseEnabled(it) },
                            modifier = Modifier.testTag("settings_lovense_toggle"),
                        )
                        if (lovenseConfig.enabled) {
                            ThemedTextField(
                                value = lovenseHostText,
                                onValueChange = { lovenseHostText = it },
                                label = { Text(stringResource(R.string.settings_lovense_host_label)) },
                                singleLine = true,
                                modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_lovense_host_field"),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ThemedTextField(
                                    value = lovenseHttpPortText,
                                    onValueChange = { lovenseHttpPortText = it.filter { ch -> ch.isDigit() }.take(5) },
                                    label = { Text(stringResource(R.string.settings_lovense_http_port_label)) },
                                    singleLine = true,
                                    modifier =
                                    Modifier
                                        .weight(1f)
                                        .testTag("settings_lovense_http_port_field"),
                                )
                                ThemedTextField(
                                    value = lovenseHttpsPortText,
                                    onValueChange = { lovenseHttpsPortText = it.filter { ch -> ch.isDigit() }.take(5) },
                                    label = { Text(stringResource(R.string.settings_lovense_https_port_label)) },
                                    singleLine = true,
                                    modifier =
                                    Modifier
                                        .weight(1f)
                                        .testTag("settings_lovense_https_port_field"),
                                )
                            }
                            ThemedSwitchRow(
                                title = stringResource(R.string.settings_lovense_https_title),
                                summary = stringResource(R.string.settings_lovense_https_summary),
                                checked = lovenseConfig.useHttps,
                                onCheckedChange = { useHttps ->
                                    host.updateLovenseEndpoint(
                                        host = lovenseHostText,
                                        httpPort = lovenseHttpPortText.toIntOrNull() ?: lovenseConfig.httpPort,
                                        httpsPort = lovenseHttpsPortText.toIntOrNull() ?: lovenseConfig.httpsPort,
                                        useHttps = useHttps,
                                    )
                                },
                                modifier = Modifier.testTag("settings_lovense_https_toggle"),
                            )
                            ThemedButton(
                                onClick = {
                                    val candidateHost = lovenseHostText.trim().ifBlank { LovenseConfig.DEFAULT_HOST }
                                    if (!LovenseLocalTlsPolicy.isAllowedLocalEndpointHost(candidateHost)) {
                                        lovenseFeedback =
                                            "Host must be 127.0.0.1, localhost, or a private LAN IP / .lovense.club host."
                                    } else {
                                        host.updateLovenseEndpoint(
                                            host = candidateHost,
                                            httpPort = lovenseHttpPortText.toIntOrNull() ?: lovenseConfig.httpPort,
                                            httpsPort = lovenseHttpsPortText.toIntOrNull() ?: lovenseConfig.httpsPort,
                                            useHttps = lovenseConfig.useHttps,
                                        )
                                        lovenseFeedback =
                                            "Saved endpoint: ${LovenseLocalTlsPolicy.buildCommandUrl(
                                                host.lovenseConfig.value,
                                            )}"
                                    }
                                },
                                shape = buttonShape,
                                variant = ThemedButtonVariant.OUTLINED,
                                modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("settings_lovense_save_endpoint_button"),
                            ) {
                                Text(stringResource(R.string.settings_lovense_save_endpoint))
                            }
                            ThemedLabeledSlider(
                                label = stringResource(R.string.settings_lovense_intensity_cap_label),
                                value = lovenseConfig.intensityCap.toFloat(),
                                onValueChange = { host.setLovenseIntensityCap(it.roundToInt()) },
                                sliderModifier = Modifier.testTag("settings_lovense_intensity_slider"),
                                valueRange =
                                LovenseConfig.MIN_INTENSITY_CAP.toFloat()..LovenseConfig.MAX_INTENSITY_CAP.toFloat(),
                                steps = LovenseConfig.MAX_INTENSITY_CAP - LovenseConfig.MIN_INTENSITY_CAP - 1,
                                unit = SliderValueUnit.INTEGER,
                                valueFormatter = { v -> "${v.roundToInt()} / 20 (${v.roundToInt() * 5}%)" },
                                summary = stringResource(R.string.settings_lovense_intensity_cap_summary),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ThemedButton(
                                    enabled = !lovenseBusy,
                                    onClick = {
                                        lovenseBusy = true
                                        lovenseFeedback = "Discovering toys…"
                                        lovenseScope.launch {
                                            try {
                                                val res = host.discoverLovenseToys()
                                                lovenseFeedback = if (res.ok) {
                                                    if (res.toys.isEmpty()) {
                                                        "Connected — no paired toys reported"
                                                    } else {
                                                        "Found ${res.toys.size} toy(s): ${res.toys.joinToString { it.displayName }}"
                                                    }
                                                } else {
                                                    "Discovery failed: ${res.message}"
                                                }
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                lovenseFeedback = "Discovery error: ${e.message ?: "unreachable"}"
                                            } finally {
                                                lovenseBusy = false
                                            }
                                        }
                                    },
                                    shape = buttonShape,
                                    variant = ThemedButtonVariant.TONAL,
                                    modifier =
                                    Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("settings_lovense_discover_button"),
                                ) {
                                    Text(stringResource(R.string.settings_lovense_discover_toys))
                                }
                                ThemedButton(
                                    enabled = !lovenseBusy,
                                    onClick = {
                                        lovenseBusy = true
                                        lovenseFeedback = "Sending test pulse…"
                                        lovenseScope.launch {
                                            try {
                                                val res = host.sendLovenseTestPulse()
                                                lovenseFeedback =
                                                    if (res.ok) "Test pulse sent!" else "Test pulse failed: ${res.message}"
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                lovenseFeedback = "Test pulse error: ${e.message ?: "unreachable"}"
                                            } finally {
                                                lovenseBusy = false
                                            }
                                        }
                                    },
                                    shape = buttonShape,
                                    variant = ThemedButtonVariant.OUTLINED,
                                    modifier =
                                    Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("settings_lovense_test_pulse_button"),
                                ) {
                                    Text(stringResource(R.string.settings_lovense_test_pulse))
                                }
                            }
                            val statusLine = lovenseFeedback ?: lovenseStatus.lastError?.let { "Error: $it" }
                            if (!statusLine.isNullOrBlank()) {
                                Text(
                                    text = statusLine,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (lovenseStatus.lastError != null) cs.error else cs.onSurfaceVariant,
                                    modifier = Modifier.linkpointPoliteStatus(),
                                )
                            }
                            if (lovenseStatus.toys.isNotEmpty()) {
                                ThemedSectionTitle(
                                    stringResource(
                                        R.string.settings_lovense_discovered_toys_header,
                                        lovenseStatus.toys.size,
                                    ),
                                )
                                for (toy in lovenseStatus.toys) {
                                    val bat = if (toy.battery >= 0) "${toy.battery}%" else "—"
                                    val stateLabel =
                                        if (toy.connected) {
                                            stringResource(R.string.settings_lovense_status_online)
                                        } else {
                                            stringResource(R.string.settings_lovense_status_offline)
                                        }
                                    Text(
                                        text =
                                        stringResource(
                                            R.string.settings_lovense_toy_item,
                                            toy.displayName,
                                            stateLabel,
                                            bat,
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurface,
                                    )
                                }
                            }
                            if (lovenseConfig.trustedOwners.isNotEmpty()) {
                                ThemedSectionTitle(
                                    stringResource(
                                        R.string.settings_lovense_trusted_owners_header,
                                        lovenseConfig.trustedOwners.size,
                                    ),
                                )
                                for (ownerId in lovenseConfig.trustedOwners) {
                                    val label = host.session.knownName(ownerId) ?: ownerId.toString().take(13)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.weight(1f),
                                        )
                                        ThemedButton(
                                            onClick = { host.revokeLovenseOwner(ownerId) },
                                            variant = ThemedButtonVariant.TEXT,
                                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                        ) {
                                            Text(stringResource(R.string.settings_lovense_revoke))
                                        }
                                    }
                                }
                            }
                            ThemedButton(
                                onClick = { showLovenseControl = !showLovenseControl },
                                shape = buttonShape,
                                variant = ThemedButtonVariant.OUTLINED,
                                modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("settings_lovense_control_button"),
                            ) {
                                Text(
                                    if (showLovenseControl) {
                                        stringResource(R.string.settings_lovense_hide_control_sheet)
                                    } else {
                                        stringResource(R.string.settings_lovense_open_control_sheet)
                                    },
                                )
                            }
                            if (showLovenseControl) {
                                LovenseControlSheet(host = host, onClose = { showLovenseControl = false })
                            }
                        }
                    }
                }
                item(key = "settings_advanced_panel") {
                    ThemedToolPanel(
                        title = "Advanced & RLVa",
                        subtitle =
                        if (rlvaEnabled) {
                            "RLVa active (${rlvaRestrictions.size} restrictions)"
                        } else {
                            "RLVa disabled"
                        },
                        accentColor = SettingsThemeStyle.sectionAccent(SettingsSectionRole.ADVANCED, activeGroup, cs, lp),
                    ) {
                        ThemedSwitchRow(
                            title = "Enable RLVa (RestrainedLove API)",
                            summary = if (rlvaEnabled) {
                                "Active (${rlvaRestrictions.size} restrictions) — objects you wear can issue @commands"
                            } else {
                                "Off by default — all scripted viewer restrictions are ignored"
                            },
                            checked = rlvaEnabled,
                            onCheckedChange = { host.setRlvaEnabled(it) },
                            modifier = Modifier.testTag("settings_rlva_toggle"),
                        )
                        if (rlvaEnabled) {
                            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))
                            ThemedSectionTitle(stringResource(R.string.settings_rlva_owner_verification_title))
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                ThemedChip(
                                    selected = rlvaOwnerVerificationMode == RlvaOwnerVerificationMode.OWNER_ONLY,
                                    onClick = { host.setRlvaOwnerVerificationMode(RlvaOwnerVerificationMode.OWNER_ONLY) },
                                    label = { Text(stringResource(R.string.settings_rlva_mode_owner_only)) },
                                    modifier =
                                    Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("settings_rlva_mode_owner_only"),
                                )
                                ThemedChip(
                                    selected = rlvaOwnerVerificationMode == RlvaOwnerVerificationMode.TRUSTED_OWNERS,
                                    onClick = {
                                        host.setRlvaOwnerVerificationMode(
                                            RlvaOwnerVerificationMode.TRUSTED_OWNERS,
                                        )
                                    },
                                    label = { Text(stringResource(R.string.settings_rlva_mode_trusted_owners)) },
                                    modifier =
                                    Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("settings_rlva_mode_trusted_owners"),
                                )
                                ThemedChip(
                                    selected = rlvaOwnerVerificationMode == RlvaOwnerVerificationMode.ALLOW_ALL,
                                    onClick = { host.setRlvaOwnerVerificationMode(RlvaOwnerVerificationMode.ALLOW_ALL) },
                                    label = { Text(stringResource(R.string.settings_rlva_mode_allow_all)) },
                                    modifier =
                                    Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("settings_rlva_mode_allow_all"),
                                )
                            }
                            Text(
                                text = when (rlvaOwnerVerificationMode) {
                                    RlvaOwnerVerificationMode.OWNER_ONLY ->
                                        stringResource(R.string.settings_rlva_mode_owner_only_desc)

                                    RlvaOwnerVerificationMode.TRUSTED_OWNERS ->
                                        stringResource(R.string.settings_rlva_mode_trusted_owners_desc)

                                    RlvaOwnerVerificationMode.ALLOW_ALL ->
                                        stringResource(R.string.settings_rlva_mode_allow_all_desc)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color =
                                if (rlvaOwnerVerificationMode == RlvaOwnerVerificationMode.ALLOW_ALL) {
                                    cs.error
                                } else {
                                    cs.onSurfaceVariant
                                },
                            )
                            if (rlvaOwnerVerificationMode == RlvaOwnerVerificationMode.TRUSTED_OWNERS) {
                                Text(
                                    text =
                                    stringResource(
                                        R.string.settings_rlva_trusted_owners_header,
                                        rlvaTrustedOwners.size,
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.onSurface,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    ThemedTextField(
                                        value = rlvaTrustedOwnerInput,
                                        onValueChange = {
                                            rlvaTrustedOwnerInput = it
                                            rlvaTrustedOwnerInvalid = false
                                        },
                                        label = { Text(stringResource(R.string.settings_rlva_trusted_owner_uuid_label)) },
                                        singleLine = true,
                                        isError = rlvaTrustedOwnerInvalid,
                                        errorMessage =
                                        if (rlvaTrustedOwnerInvalid) {
                                            stringResource(R.string.settings_rlva_trusted_owner_invalid)
                                        } else {
                                            null
                                        },
                                        modifier =
                                        Modifier
                                            .weight(1f)
                                            .testTag("settings_rlva_trusted_owner_input"),
                                    )
                                    ThemedButton(
                                        onClick = {
                                            val parsed =
                                                runCatching {
                                                    UUID.fromString(
                                                        rlvaTrustedOwnerInput.trim(),
                                                    )
                                                }.getOrNull()
                                            if (parsed != null && host.addRlvaTrustedOwner(parsed)) {
                                                rlvaTrustedOwnerInput = ""
                                                rlvaTrustedOwnerInvalid = false
                                            } else {
                                                rlvaTrustedOwnerInvalid = true
                                            }
                                        },
                                        shape = buttonShape,
                                        modifier =
                                        Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("settings_rlva_trusted_owner_add"),
                                    ) {
                                        Text(stringResource(R.string.settings_rlva_trusted_owner_add))
                                    }
                                }
                                if (rlvaTrustedOwners.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.settings_rlva_trusted_owner_empty),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                    )
                                } else {
                                    val sortedOwners =
                                        remember(rlvaTrustedOwners) {
                                            rlvaTrustedOwners.sortedBy { it.toString() }
                                        }
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        for (ownerId in sortedOwners) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Text(
                                                    text = ownerId.toString(),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = cs.onSurface,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                IconButton(
                                                    onClick = { host.removeRlvaTrustedOwner(ownerId) },
                                                    modifier =
                                                    Modifier
                                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                        .testTag("settings_rlva_trusted_owner_remove_$ownerId"),
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Filled.Delete,
                                                        contentDescription =
                                                        stringResource(
                                                            R.string.settings_rlva_remove_trusted_owner_cd,
                                                            ownerId.toString(),
                                                        ),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            ThemedButton(
                                onClick = { showRlvaAudit = !showRlvaAudit },
                                shape = buttonShape,
                                modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("settings_rlva_audit_button"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Text(
                                    if (showRlvaAudit) {
                                        "Hide Active Restrictions"
                                    } else {
                                        "Inspect Active Restrictions (${rlvaRestrictions.size})"
                                    },
                                )
                            }
                        }
                        if (showRlvaAudit) {
                            RlvaAuditSheet(host = host, onClose = { showRlvaAudit = false })
                        }
                    }
                }
                item(key = "settings_local_region_panel") {
                    LocalRegionSettingsPanel(
                        accentColor = SettingsThemeStyle.sectionAccent(SettingsSectionRole.ADVANCED, activeGroup, cs, lp),
                    )
                }
                item(key = "settings_security_panel") {
                    SecurityBiometricSettingsPanel(
                        host = host,
                        accentColor = SettingsThemeStyle.sectionAccent(SettingsSectionRole.ADVANCED, activeGroup, cs, lp),
                        buttonShape = buttonShape,
                    )
                }
                item(key = "settings_backup_restore_reset_panel") {
                    BackupRestoreResetSection(
                        host = host,
                        accentColor = SettingsThemeStyle.sectionAccent(SettingsSectionRole.STORAGE, activeGroup, cs, lp),
                    )
                }
                item(key = "settings_diagnostics_panel") {
                    ThemedToolPanel(
                        title = "Developer Settings, Diagnostics & Bug Reporting",
                        subtitle =
                        "${reportCount.size} recorded · " +
                            if (autoCapture) "auto-capture on" else "auto-capture off",
                        accentColor =
                        SettingsThemeStyle.sectionAccent(
                            SettingsSectionRole.DIAGNOSTICS,
                            activeGroup,
                            cs,
                            lp,
                        ),
                    ) {
                        ThemedButton(
                            onClick = onOpenDeveloperSettings,
                            shape = buttonShape,
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("settings_open_developer_settings"),
                            variant = ThemedButtonVariant.TONAL,
                        ) {
                            Icon(Icons.Filled.Build, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                stringResource(
                                    R.string.shell_more_developer_settings_3d_hud_log,
                                    if (developerMode) "On" else "Off",
                                    if (autoSaveDownloads) "On" else "Off",
                                    if (performanceMonitor) "On" else "Off",
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SecurityBiometricSettingsPanel(
    host: ViewerHost,
    accentColor: Color,
    buttonShape: androidx.compose.ui.graphics.Shape,
) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val capability = remember(context) { BiometricGate.capability(context) }
    val paymentConfirmEnabled by host.biometricPaymentConfirmEnabled.collectAsState()
    val paymentThreshold by host.biometricPaymentThresholdLinden.collectAsState()
    val savedAccountUnlockEnabled by host.biometricSavedAccountUnlockEnabled.collectAsState()
    var customThresholdInput by rememberSaveable(paymentThreshold) {
        mutableStateOf(paymentThreshold.toString())
    }

    val subtitle =
        if (!capability.isAvailable) {
            stringResource(R.string.settings_security_subtitle_unavailable)
        } else {
            val parts = buildList {
                if (paymentConfirmEnabled) {
                    if (paymentThreshold == 0) {
                        add(stringResource(R.string.settings_security_subtitle_payments_all))
                    } else {
                        add(
                            stringResource(
                                R.string.settings_security_subtitle_payments_threshold,
                                paymentThreshold,
                            ),
                        )
                    }
                }
                if (savedAccountUnlockEnabled) {
                    add(stringResource(R.string.settings_security_subtitle_saved_accounts))
                }
            }
            if (parts.isEmpty()) {
                stringResource(R.string.settings_security_subtitle_off)
            } else {
                parts.joinToString(" · ")
            }
        }

    ThemedToolPanel(
        title = stringResource(R.string.settings_security_panel_title),
        subtitle = subtitle,
        accentColor = accentColor,
        modifier = Modifier.testTag("settings_security_panel"),
    ) {
        if (!capability.isAvailable) {
            ThemedCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.settings_security_unavailable_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .testTag("settings_security_unavailable_notice"),
                )
            }
        }
        ThemedSwitchRow(
            title = stringResource(R.string.settings_security_biometric_payment_title),
            summary = when {
                !paymentConfirmEnabled -> stringResource(R.string.settings_security_biometric_payment_summary_off)

                paymentThreshold == 0 -> stringResource(R.string.settings_security_biometric_payment_summary_on_all)

                else -> stringResource(
                    R.string.settings_security_biometric_payment_summary_on_threshold,
                    paymentThreshold,
                )
            },
            checked = paymentConfirmEnabled,
            onCheckedChange = { host.setBiometricPaymentConfirmEnabled(it) },
            modifier = Modifier.testTag("settings_biometric_payment_toggle"),
        )
        if (paymentConfirmEnabled) {
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))
            ThemedSectionTitle(stringResource(R.string.settings_security_threshold_section_title))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (preset in BiometricGatePolicy.THRESHOLD_PRESETS_LINDEN) {
                    ThemedChip(
                        selected = paymentThreshold == preset,
                        onClick = {
                            host.setBiometricPaymentThresholdLinden(preset)
                            customThresholdInput = preset.toString()
                        },
                        label = {
                            Text(
                                if (preset == 0) {
                                    stringResource(R.string.settings_security_threshold_preset_all)
                                } else {
                                    stringResource(R.string.settings_security_threshold_preset_amount, preset)
                                },
                            )
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("settings_biometric_threshold_preset_$preset"),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedTextField(
                    value = customThresholdInput,
                    onValueChange = { raw ->
                        customThresholdInput = BiometricGatePolicy.sanitizeThresholdInput(raw)
                    },
                    label = { Text(stringResource(R.string.settings_security_threshold_custom_label)) },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_biometric_threshold_input"),
                )
                ThemedButton(
                    onClick = {
                        val parsed = customThresholdInput.toIntOrNull() ?: paymentThreshold
                        val clamped = BiometricGatePolicy.clampThreshold(parsed)
                        host.setBiometricPaymentThresholdLinden(clamped)
                        customThresholdInput = clamped.toString()
                    },
                    shape = buttonShape,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("settings_biometric_threshold_apply"),
                ) {
                    Text(stringResource(R.string.settings_security_threshold_apply))
                }
            }
        }
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))
        ThemedSwitchRow(
            title = stringResource(R.string.settings_security_biometric_account_title),
            summary = stringResource(
                if (savedAccountUnlockEnabled) {
                    R.string.settings_security_biometric_account_summary_on
                } else {
                    R.string.settings_security_biometric_account_summary_off
                },
            ),
            checked = savedAccountUnlockEnabled,
            onCheckedChange = { host.setBiometricSavedAccountUnlockEnabled(it) },
            modifier = Modifier.testTag("settings_biometric_account_unlock_toggle"),
        )
    }
}

@Composable
internal fun LocalRegionSettingsPanel(accentColor: androidx.compose.ui.graphics.Color) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val prefs = remember(context) { Prefs(context) }
    val status by LocalGridRuntime.status.collectAsState()
    var enabled by remember { mutableStateOf(prefs.localGridEnabled) }
    var shareable by remember { mutableStateOf(prefs.localGridShareable) }
    var previousStatus by remember { mutableStateOf<LocalGridStatus?>(null) }
    var statusLiveAnnouncement by remember { mutableStateOf<String?>(null) }
    var clipboardNotice by remember { mutableStateOf<String?>(null) }
    val loginUrl = (status as? LocalGridStatus.Hosting)?.loginUrl
    val inviteCode = (status as? LocalGridStatus.Hosting)?.inviteCode
    val effectiveEnabled = enabled || status is LocalGridStatus.Starting || status is LocalGridStatus.Hosting

    LaunchedEffect(status, shareable) {
        if (status is LocalGridStatus.Failed) enabled = false
        val prev = previousStatus
        if (prev != null && prev != status) {
            statusLiveAnnouncement = when (status) {
                is LocalGridStatus.Starting -> "Starting local region simulator"

                is LocalGridStatus.Hosting -> if (shareable) {
                    "Local region running and shared on Wi-Fi or LAN"
                } else {
                    "Local region running on this device only"
                }

                is LocalGridStatus.Stopped -> "Local region simulator stopped"

                is LocalGridStatus.Failed -> null
            }
        }
        previousStatus = status
    }

    fun applySettings(
        run: Boolean,
        lan: Boolean,
    ) {
        enabled = run
        shareable = lan
        prefs.localGridEnabled = run
        prefs.localGridShareable = lan
        val intent =
            Intent(context, LocalGridService::class.java)
                .putExtra(LocalGridService.EXTRA_ENABLED, run)
                .putExtra(LocalGridService.EXTRA_SHAREABLE, lan)
        if (run) {
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                enabled = false
                prefs.localGridEnabled = false
                LocalGridRuntime.update(
                    LocalGridStatus.Failed(e.message ?: "Could not start Local Region foreground service"),
                )
            }
        } else {
            context.stopService(intent)
            LocalGridRuntime.update(LocalGridStatus.Stopped)
        }
    }

    ThemedToolPanel(
        title = "Your Local Region",
        subtitle =
        when {
            status is LocalGridStatus.Starting -> "Starting the single-region simulator"
            status is LocalGridStatus.Hosting && shareable -> "Running · visitors on this Wi-Fi/LAN can join"
            status is LocalGridStatus.Hosting -> "Running · this device only"
            status is LocalGridStatus.Failed -> "Could not start · ${(status as LocalGridStatus.Failed).message}"
            else -> "Host the fixed Linkpoint single-region sandbox"
        },
        accentColor = accentColor,
    ) {
        Text(
            stringResource(R.string.shell_more_a_compact_single_region_opensim),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ThemedSwitchRow(
            title = "Run local region",
            summary = if (effectiveEnabled) {
                "A foreground notification keeps the region available while Linkpoint runs"
            } else {
                "Start or stop the simulator on this device"
            },
            checked = effectiveEnabled,
            onCheckedChange = { applySettings(it, shareable) },
            modifier = Modifier.testTag("settings_local_region_toggle"),
        )
        Text(stringResource(R.string.shell_more_access), style = MaterialTheme.typography.labelLarge)
        Column(Modifier.selectableGroup()) {
            listOf(false to "Device only", true to "Share on Wi-Fi/LAN").forEach { (lan, label) ->
                ThemedRadioRow(
                    title = label,
                    summary = if (lan) {
                        "Other Linkpoint viewers on the same local network can visit"
                    } else {
                        "Only this app on this device can connect"
                    },
                    selected = shareable == lan,
                    onClick = { applySettings(effectiveEnabled, lan) },
                    modifier =
                    Modifier.testTag(
                        if (lan) "settings_local_region_lan" else "settings_local_region_device",
                    ),
                )
            }
        }
        if (!statusLiveAnnouncement.isNullOrBlank()) {
            Box(
                modifier =
                Modifier
                    .size(1.dp)
                    .linkpointPoliteStatus(announcement = statusLiveAnnouncement)
                    .testTag("settings_local_region_live_status"),
            )
        }
        if (loginUrl != null && status is LocalGridStatus.Hosting) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(loginUrl, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                ThemedEntityActionButton(
                    actionLabel = stringResource(R.string.shell_more_copy),
                    entityName = "Login URL",
                    style = EntityActionButtonStyle.TEXT,
                    onClick = {
                        scope.launch {
                            clipboard.setClipEntry(
                                ClipData.newPlainText("Local region login URL", loginUrl).toClipEntry(),
                            )
                            clipboardNotice = "Copied local region login URL to clipboard"
                        }
                    },
                )
            }
            if (shareable && inviteCode != null) {
                var showLocalRegionQr by rememberSaveable { mutableStateOf(false) }
                val localRegionQrPayload = remember(loginUrl, inviteCode) {
                    PairingPayloadCodec.encodeLocalRegion(loginUrl = loginUrl, inviteCode = inviteCode)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.shell_more_invite_code, inviteCode),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    ThemedEntityActionButton(
                        actionLabel = stringResource(R.string.shell_more_copy),
                        entityName = "Invite code",
                        style = EntityActionButtonStyle.TEXT,
                        onClick = {
                            scope.launch {
                                clipboard.setClipEntry(
                                    ClipData.newPlainText("Local region invite code", inviteCode).toClipEntry(),
                                )
                                clipboardNotice = "Copied local region invite code to clipboard"
                            }
                        },
                    )
                }
                if (localRegionQrPayload != null) {
                    ThemedButton(
                        onClick = { showLocalRegionQr = true },
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier =
                        Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("settings_local_region_show_qr"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.QrCode2,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.qr_action_show))
                    }
                    if (showLocalRegionQr) {
                        QrPairingSheet(
                            title = stringResource(R.string.qr_sheet_title_local_region),
                            qrPayload = localRegionQrPayload,
                            summaryRows = listOf(
                                QrSummaryRow(stringResource(R.string.qr_summary_login_url), loginUrl),
                                QrSummaryRow(stringResource(R.string.qr_summary_invite_code), inviteCode),
                            ),
                            isSensitive = true,
                            copyActionLabel = stringResource(R.string.qr_copy_invite),
                            onCopyClick = {
                                scope.launch {
                                    clipboard.setClipEntry(
                                        ClipData.newPlainText("Local region invite", localRegionQrPayload).toClipEntry(),
                                    )
                                    clipboardNotice = "Copied local region pairing URI to clipboard"
                                }
                            },
                            onDismiss = { showLocalRegionQr = false },
                        )
                    }
                }
                Text(
                    stringResource(R.string.shell_more_add_this_login_url_as),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val copiedMessage = clipboardNotice
            if (!copiedMessage.isNullOrBlank()) {
                Text(
                    text = copiedMessage,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier =
                    Modifier
                        .linkpointPoliteStatus()
                        .testTag("settings_local_region_clipboard_status"),
                )
            }
        } else if (status is LocalGridStatus.Failed) {
            Text(
                (status as LocalGridStatus.Failed).message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier =
                Modifier
                    .linkpointAssertiveAlert()
                    .testTag("settings_local_region_error"),
            )
        } else if (shareable && effectiveEnabled) {
            Text(
                stringResource(R.string.shell_more_the_share_address_appears_after),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DiagnosticsScreen(host: ViewerHost) {
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeGridProfile = subViewSelections[ScreenSubViewRegistry.SCREEN_DIAGNOSTICS] ?: "agni"
    DiagnosticsAndBugReportsContent(host = host, gridProfileFilter = activeGridProfile)
}

private enum class BlockFilter {
    ALL,
    RESIDENTS,
    OBJECTS,
}

/**
 * Flip a single [MuteFlags] channel bit in the inverted Second Life mute bitmask
 * (`0` = muted, `1` = allowed). Keeps the entry active with [MuteFlags.ALL] when
 * all four channels are allowed so explicit unblock remains user-driven.
 */
internal fun toggleMutePropertyFlag(
    currentFlags: Long,
    propertyFlag: Long,
): Long = (currentFlags xor propertyFlag) and 0xFFFFFFFFL

internal data class BlockTargetResolution(
    val uuid: UUID? = null,
    val name: String = "",
    val nameErrorRes: Int? = null,
    val uuidErrorRes: Int? = null,
)

/**
 * Resolve the target UUID and display name for [AddBlockDialog] in Resident, Object,
 * or By-name mode, validating optional fallback UUID input and rejecting self-blocks.
 */
internal fun resolveBlockTarget(
    type: MuteType,
    query: String,
    uuidInput: String,
    selectedResident: ResidentSuggestion?,
    selectedObject: AreaSearchItem?,
    knownNames: Map<UUID, String>,
    selfId: UUID?,
): BlockTargetResolution {
    val trimmedQuery = query.trim()
    val trimmedUuid = uuidInput.trim()
    if (type == MuteType.BY_NAME) {
        return if (trimmedQuery.isEmpty()) {
            BlockTargetResolution(nameErrorRes = R.string.shell_more_block_error_empty_name)
        } else {
            BlockTargetResolution(uuid = null, name = trimmedQuery)
        }
    }

    val explicitUuid = if (trimmedUuid.isNotEmpty()) {
        val parsed = parseFallbackUuid(trimmedUuid)
            ?: return BlockTargetResolution(uuidErrorRes = R.string.shell_more_block_error_invalid_uuid)
        parsed
    } else {
        null
    }

    val resolvedId: UUID? = when (type) {
        MuteType.AGENT -> selectedResident?.agentId ?: explicitUuid ?: parseFallbackUuid(trimmedQuery)
        MuteType.OBJECT -> selectedObject?.fullId ?: explicitUuid ?: parseFallbackUuid(trimmedQuery)
        else -> explicitUuid ?: parseFallbackUuid(trimmedQuery)
    }

    if (resolvedId == null || resolvedId == MuteListCodec.NULL_UUID) {
        return BlockTargetResolution(
            nameErrorRes = if (type == MuteType.OBJECT) {
                R.string.shell_more_block_error_select_object
            } else {
                R.string.shell_more_block_error_select_resident
            },
        )
    }

    if (type == MuteType.AGENT && selfId != null && resolvedId == selfId) {
        return BlockTargetResolution(
            nameErrorRes = if (explicitUuid == null) R.string.shell_more_block_error_self else null,
            uuidErrorRes = if (explicitUuid != null) R.string.shell_more_block_error_self else null,
        )
    }

    val resolvedName = when (type) {
        MuteType.AGENT -> selectedResident?.name
        MuteType.OBJECT -> selectedObject?.name
        else -> null
    } ?: knownNames[resolvedId]?.takeIf { it.isNotBlank() }
        ?: trimmedQuery.takeIf { it.isNotEmpty() && parseFallbackUuid(it) == null }.orEmpty()

    return BlockTargetResolution(uuid = resolvedId, name = resolvedName)
}

private data class MuteFlagChipSpec(
    val flag: Long,
    @param:StringRes val labelRes: Int,
    val tagSuffix: String,
)

private val MUTE_FLAG_SPECS = listOf(
    MuteFlagChipSpec(MuteFlags.TEXT_CHAT, R.string.shell_more_mute_flag_text, "text"),
    MuteFlagChipSpec(MuteFlags.VOICE_CHAT, R.string.shell_more_mute_flag_voice, "voice"),
    MuteFlagChipSpec(MuteFlags.PARTICLES, R.string.shell_more_mute_flag_particles, "particles"),
    MuteFlagChipSpec(MuteFlags.OBJECT_SOUNDS, R.string.shell_more_mute_flag_sounds, "sounds"),
)

@Composable
private fun MuteFlagChipsRow(
    flags: Long,
    tagPrefix: String,
    onToggleFlag: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (spec in MUTE_FLAG_SPECS) {
            val muted = (flags and spec.flag) == 0L
            ThemedChip(
                selected = muted,
                onClick = { onToggleFlag(spec.flag) },
                label = { Text(stringResource(spec.labelRes)) },
                modifier = Modifier.testTag("${tagPrefix}_${spec.tagSuffix}"),
            )
        }
    }
}

@Composable
internal fun BlockedListScreen(host: ViewerHost) {
    val entries by host.session.muteList.collectAsState()
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_MUTE_LIST] ?: "all"
    val filter = when (activeSubView) {
        "residents" -> BlockFilter.RESIDENTS
        "objects" -> BlockFilter.OBJECTS
        else -> BlockFilter.ALL
    }
    var search by rememberSaveable { mutableStateOf("") }
    var showAddDialog by remember { mutableStateOf(false) }

    val filtered =
        remember(entries, filter, search) {
            val q = search.trim().lowercase()
            entries
                .filter { e ->
                    val typeOk =
                        when (filter) {
                            BlockFilter.ALL -> true
                            BlockFilter.RESIDENTS -> e.type == MuteType.AGENT || e.type == MuteType.BY_NAME
                            BlockFilter.OBJECTS -> e.type == MuteType.OBJECT
                        }
                    val queryOk =
                        q.isEmpty() ||
                            e.name.lowercase().contains(q) ||
                            (
                                e.id != MuteListCodec.NULL_UUID &&
                                    e.id
                                        .toString()
                                        .lowercase()
                                        .contains(q)
                                )
                    typeOk && queryOk
                }.sortedWith(compareBy<MuteEntry> { it.type.code }.thenBy { it.name.lowercase() })
        }

    Column(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedTextField(
                    value = search,
                    onValueChange = { search = it },
                    label = { Text(stringResource(R.string.shell_more_filter_blocked_residents_objects)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("blocked_search_input"),
                )
                ThemedButton(
                    onClick = { showAddDialog = true },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("blocked_add_button"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) { Text(stringResource(R.string.shell_more_add_block)) }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        if (filtered.isEmpty()) {
            LinkpointStateBlock(
                message = if (entries.isEmpty()) {
                    "Nobody and nothing is blocked."
                } else {
                    "No blocked entries match the current filter."
                },
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                items(
                    filtered,
                    key = { e -> "${e.type.code}:${e.id}:${e.name}" },
                ) { entry ->
                    val displayName =
                        entry.name.ifBlank {
                            host.session.knownName(entry.id) ?: "—"
                        }
                    val detail =
                        buildString {
                            append(entry.type.label)
                            if (entry.id != MuteListCodec.NULL_UUID) {
                                append(" · ")
                                append(entry.id)
                            }
                        }
                    Column(Modifier.fillMaxWidth()) {
                        SafeListItem(
                            headlineContent = {
                                Text(displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            supportingContent = {
                                Text(detail, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            trailingContent = {
                                ThemedButton(
                                    onClick = { host.session.unmuteEntry(entry) },
                                    modifier = Modifier.testTag("blocked_unblock_${entry.id}_${entry.name}"),
                                    variant = ThemedButtonVariant.OUTLINED,
                                ) { Text(stringResource(R.string.shell_more_unblock)) }
                            },
                        )
                        if (entry.type != MuteType.BY_NAME && entry.id != MuteListCodec.NULL_UUID) {
                            MuteFlagChipsRow(
                                flags = entry.flags,
                                tagPrefix = "blocked_flag_${entry.id}",
                                onToggleFlag = { flag ->
                                    host.session.muteEntity(
                                        id = entry.id,
                                        name = entry.name,
                                        isObject = entry.type == MuteType.OBJECT,
                                        flags = toggleMutePropertyFlag(entry.flags, flag),
                                        muteType = entry.type,
                                    )
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }

    if (showAddDialog) {
        AddBlockDialog(
            host = host,
            onDismiss = { showAddDialog = false },
            onAdd = { uuid, name, type, flags ->
                when (type) {
                    MuteType.BY_NAME -> host.session.muteByName(name)

                    MuteType.OBJECT -> if (uuid != null) {
                        host.session.muteEntity(
                            id = uuid,
                            name = name,
                            isObject = true,
                            flags = flags,
                            muteType = MuteType.OBJECT,
                        )
                    }

                    else -> if (uuid != null) {
                        host.session.muteEntity(
                            id = uuid,
                            name = name,
                            isObject = false,
                            flags = flags,
                            muteType = type,
                        )
                    }
                }
                showAddDialog = false
            },
        )
    }
}

@Composable
private fun AddBlockDialog(
    host: ViewerHost,
    onDismiss: () -> Unit,
    onAdd: (uuid: UUID?, name: String, type: MuteType, flags: Long) -> Unit,
) {
    val ctx = LocalContext.current
    val nearbyAvatars by host.session.nearby.collectAsState()
    val friends by host.session.friends.collectAsState()
    val knownNames by host.session.knownNames.collectAsState()
    val gridSearch by host.session.gridSearch.collectAsState()

    var selectedType by remember { mutableStateOf(MuteType.AGENT) }
    var query by remember { mutableStateOf("") }
    var uuidInput by remember { mutableStateOf("") }
    var selectedResident by remember { mutableStateOf<ResidentSuggestion?>(null) }
    var selectedObject by remember { mutableStateOf<AreaSearchItem?>(null) }
    var flags by remember { mutableStateOf(MuteFlags.DEFAULT) }
    var nameError by remember { mutableStateOf<String?>(null) }
    var uuidError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(selectedType, query) {
        if (selectedType == MuteType.AGENT) {
            val trimmed = query.trim()
            if (trimmed.length >= 2) {
                delay(250)
                host.session.searchPeople(trimmed)
            }
        }
    }

    val residentSuggestions =
        remember(selectedType, query, gridSearch.people, nearbyAvatars, friends, knownNames, host.session.selfId) {
            if (selectedType != MuteType.AGENT) {
                emptyList()
            } else {
                buildResidentSuggestions(
                    query = query,
                    directoryPeople = gridSearch.people,
                    nearbyAvatars = nearbyAvatars,
                    friends = friends,
                    knownNames = knownNames,
                    selfId = host.session.selfId,
                ).take(8)
            }
        }

    val refPos by rememberQuantizedAgentPosition(host.session.agentPosition)
    val debouncedObjectQuery by rememberDebouncedValue(query, AREA_SEARCH_DEBOUNCE_MS)
    val debouncedKnownNames by rememberDebouncedValue(knownNames, AREA_SEARCH_DEBOUNCE_MS)
    val objectSuggestions by produceState<List<AreaSearchItem>>(
        initialValue = emptyList(),
        keys = arrayOf(selectedType, debouncedObjectQuery, debouncedKnownNames, refPos),
    ) {
        value = if (selectedType != MuteType.OBJECT) {
            emptyList()
        } else {
            withContext(Dispatchers.Default) {
                AreaSearchEngine.search(
                    scene = host.session.scene,
                    referencePos = refPos,
                    query = AreaSearchQuery(
                        text = debouncedObjectQuery,
                        includeObjects = true,
                        includeAvatars = false,
                    ),
                    nameLookup = { host.session.knownName(it) },
                ).filter { it.fullId != null && it.fullId != MuteListCodec.NULL_UUID }
                    .take(8)
            }
        }
    }

    ThemedDialog(
        title = stringResource(R.string.shell_more_add_to_block_list),
        onDismissRequest = onDismiss,
        confirmButton = {
            ThemedButton(
                onClick = {
                    val resolution = resolveBlockTarget(
                        type = selectedType,
                        query = query,
                        uuidInput = uuidInput,
                        selectedResident = selectedResident,
                        selectedObject = selectedObject,
                        knownNames = knownNames,
                        selfId = host.session.selfId,
                    )
                    if (resolution.nameErrorRes != null || resolution.uuidErrorRes != null) {
                        nameError = resolution.nameErrorRes?.let { ctx.getString(it) }
                        uuidError = resolution.uuidErrorRes?.let { ctx.getString(it) }
                    } else {
                        onAdd(
                            resolution.uuid,
                            resolution.name,
                            selectedType,
                            if (selectedType == MuteType.BY_NAME) MuteFlags.DEFAULT else flags,
                        )
                    }
                },
            ) { Text(stringResource(R.string.shell_more_block)) }
        },
        dismissButton = {
            ThemedButton(onClick = onDismiss, variant = ThemedButtonVariant.TEXT) {
                Text(stringResource(R.string.shell_login_cancel))
            }
        },
    ) {
        Row(
            modifier = Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (t in listOf(MuteType.AGENT, MuteType.OBJECT, MuteType.BY_NAME)) {
                ThemedChip(
                    selected = selectedType == t,
                    onClick = {
                        selectedType = t
                        selectedResident = null
                        selectedObject = null
                        nameError = null
                        uuidError = null
                    },
                    label = { Text(t.label) },
                    modifier = Modifier.testTag("block_type_${t.name.lowercase()}"),
                )
            }
        }
        ThemedTextField(
            value = query,
            onValueChange = {
                query = it
                nameError = null
                val trimmed = it.trim()
                if (selectedResident != null && !selectedResident!!.name.contains(trimmed, ignoreCase = true)) {
                    selectedResident = null
                }
                if (selectedObject != null && !selectedObject!!.name.contains(trimmed, ignoreCase = true)) {
                    selectedObject = null
                }
            },
            label = {
                Text(
                    stringResource(
                        when (selectedType) {
                            MuteType.AGENT -> R.string.shell_more_block_search_residents
                            MuteType.OBJECT -> R.string.shell_more_block_search_objects
                            else -> R.string.shell_more_block_exact_name
                        },
                    ),
                )
            },
            leadingIcon = if (selectedType != MuteType.BY_NAME) {
                {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                    )
                }
            } else {
                null
            },
            isError = nameError != null,
            supportingText = nameError?.let { err -> { Text(err) } },
            singleLine = true,
            modifier =
            Modifier
                .fillMaxWidth()
                .linkpointFieldError(nameError)
                .testTag("block_name_input"),
        )
        if (selectedType == MuteType.AGENT) {
            if (residentSuggestions.isEmpty()) {
                Text(
                    text = stringResource(R.string.shell_more_block_no_residents),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.linkpointPoliteStatus(),
                )
            } else {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        residentSuggestions.forEachIndexed { index, suggestion ->
                            val isSelected = selectedResident?.agentId == suggestion.agentId
                            SafeListItem(
                                headlineContent = {
                                    Text(suggestion.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                supportingContent = {
                                    Text(suggestion.source, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                trailingContent = if (isSelected) {
                                    {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                } else {
                                    null
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .background(
                                        if (isSelected) {
                                            MaterialTheme.colorScheme.surfaceContainerHigh
                                        } else {
                                            Color.Transparent
                                        },
                                    )
                                    .clickable(role = Role.Button) {
                                        selectedResident = suggestion
                                        uuidInput = ""
                                        nameError = null
                                        uuidError = null
                                    }
                                    .testTag("block_resident_suggestion_${suggestion.agentId}"),
                            )
                            if (index < residentSuggestions.lastIndex) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                }
            }
        } else if (selectedType == MuteType.OBJECT) {
            if (objectSuggestions.isEmpty()) {
                Text(
                    text = stringResource(R.string.shell_more_block_no_objects),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.linkpointPoliteStatus(),
                )
            } else {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        objectSuggestions.forEachIndexed { index, obj ->
                            val objId = obj.fullId ?: return@forEachIndexed
                            val isSelected = selectedObject?.fullId == objId
                            val subtitle = buildString {
                                append("${obj.distanceMeters.roundToInt()} m")
                                obj.ownerName?.takeIf { it.isNotBlank() }?.let {
                                    append(" · ")
                                    append(it)
                                }
                            }
                            SafeListItem(
                                headlineContent = {
                                    Text(obj.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                supportingContent = {
                                    Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                trailingContent = if (isSelected) {
                                    {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                } else {
                                    null
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .background(
                                        if (isSelected) {
                                            MaterialTheme.colorScheme.surfaceContainerHigh
                                        } else {
                                            Color.Transparent
                                        },
                                    )
                                    .clickable(role = Role.Button) {
                                        selectedObject = obj
                                        uuidInput = ""
                                        nameError = null
                                        uuidError = null
                                    }
                                    .testTag("block_object_suggestion_$objId"),
                            )
                            if (index < objectSuggestions.lastIndex) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                }
            }
        }
        if (selectedType != MuteType.BY_NAME) {
            MuteFlagChipsRow(
                flags = flags,
                tagPrefix = "block_dialog_flag",
                onToggleFlag = { flag -> flags = toggleMutePropertyFlag(flags, flag) },
                modifier = Modifier.fillMaxWidth(),
            )
            ThemedTextField(
                value = uuidInput,
                onValueChange = {
                    uuidInput = it
                    uuidError = null
                    if (it.isNotBlank()) {
                        selectedResident = null
                        selectedObject = null
                    }
                },
                label = { Text(stringResource(R.string.shell_more_block_uuid_optional)) },
                isError = uuidError != null,
                supportingText = uuidError?.let { err -> { Text(err) } },
                singleLine = true,
                modifier =
                Modifier
                    .fillMaxWidth()
                    .linkpointFieldError(uuidError)
                    .testTag("block_uuid_input"),
            )
        }
    }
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
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("cache_screen"),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        storageAndCacheSettingsItems(host)
    }
}

/**
 * Standalone Notices screen mapped to canonical route `NOTICES`
 * (`ScreenSubViewRegistry.SCREEN_NOTICES`) with `IM` and `System` sub-view filtering.
 */
@Composable
fun NoticesScreen(
    host: ViewerHost,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val notifications by host.session.notifications.collectAsState()
    val groupNotices by host.session.groupNotices.collectAsState()
    val subViews by host.subViews.activeSubViews.collectAsState()
    val activeSubView = subViews[ScreenSubViewRegistry.SCREEN_NOTICES] ?: "im"

    val filteredNotifications = remember(notifications, activeSubView) {
        if (activeSubView == "im") {
            notifications.filter { it.kind == NotificationKind.OFFER || it.kind == NotificationKind.WEB_LINK }
        } else {
            notifications.filter { it.kind == NotificationKind.SIMULATOR_ALERT || it.kind == NotificationKind.SCRIPT_DIALOG || it.kind == NotificationKind.SCRIPT_PERMISSION }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(12.dp)
            .testTag("notices_screen"),
        contentAlignment = Alignment.TopCenter,
    ) {
        ThemedToolPanel(
            title = stringResource(R.string.more_notices_label),
            subtitle = stringResource(R.string.more_notices_subtitle),
            accentColor = cs.primary,
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedFlowActionRow(horizontalSpacing = 8.dp, verticalSpacing = 6.dp) {
                    ThemedChip(
                        selected = activeSubView == "im",
                        onClick = { host.subViews.select(ScreenSubViewRegistry.SCREEN_NOTICES, "im") },
                        label = { Text("IM") },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("notices_tab_im"),
                    )
                    ThemedChip(
                        selected = activeSubView == "system",
                        onClick = { host.subViews.select(ScreenSubViewRegistry.SCREEN_NOTICES, "system") },
                        label = { Text("System") },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("notices_tab_system"),
                    )
                }
                if (notifications.any { it.status == NotificationStatus.UNREAD }) {
                    ThemedButton(
                        onClick = { host.session.markAllNotificationsRead() },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("notices_mark_all_read"),
                        variant = ThemedButtonVariant.TEXT,
                    ) {
                        Icon(Icons.Filled.MarkEmailRead, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.notices_mark_all_read))
                    }
                }
            }

            if (filteredNotifications.isEmpty() && (activeSubView == "im" || groupNotices.isEmpty())) {
                LinkpointStateBlock(
                    kind = StateBlockKind.EMPTY,
                    title = stringResource(R.string.more_notices_label),
                    message = stringResource(
                        if (activeSubView == "im") R.string.notices_empty_im else R.string.notices_empty_system,
                    ),
                    icon = Icons.Filled.Notifications,
                    modifier = Modifier.fillMaxWidth().testTag("notices_empty_state"),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(filteredNotifications, key = { it.id }) { item ->
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = cs.surfaceContainerLow,
                            border = BorderStroke(1.dp, cs.outlineVariant),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .clickable(role = Role.Button) { host.session.markNotificationRead(item.id) },
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = item.title.ifBlank { "—" },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = if (item.status == NotificationStatus.UNREAD) FontWeight.Bold else FontWeight.Medium,
                                )
                                if (item.subtitle.isNotBlank()) {
                                    Text(
                                        text = item.subtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.primary,
                                    )
                                }
                                if (item.body.isNotBlank()) {
                                    Text(
                                        text = item.body,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                    if (activeSubView == "system") {
                        items(groupNotices, key = { "gn_${it.id}" }) { notice ->
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = cs.surfaceContainerLow,
                                border = BorderStroke(1.dp, cs.outlineVariant),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = notice.subject.ifBlank { notice.groupName.ifBlank { "—" } },
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = "${notice.groupName.ifBlank { "—" }} · ${notice.senderName.ifBlank { "—" }}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.primary,
                                    )
                                    if (notice.body.isNotBlank()) {
                                        Text(
                                            text = notice.body,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onSurfaceVariant,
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

/**
 * Standalone resident Profile screen mapped to canonical route `PROFILE`
 * (`ScreenSubViewRegistry.SCREEN_PROFILE`) with `2nd Life` and `Picks` sub-views.
 */
@Composable
fun ProfileScreen(
    host: ViewerHost,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val subViews by host.subViews.activeSubViews.collectAsState()
    val activeSubView = subViews[ScreenSubViewRegistry.SCREEN_PROFILE] ?: "2nd_life"
    val selfId = host.session.selfId
    var profile by remember(selfId) { mutableStateOf<AvatarProfile?>(null) }
    var picks by remember(selfId) { mutableStateOf<List<AvatarPickSummary>>(emptyList()) }
    var loading by remember(selfId) { mutableStateOf(selfId != null) }

    LaunchedEffect(selfId) {
        if (selfId == null) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        profile = runCatching { host.session.requestProfile(selfId) }.getOrNull()
        picks = runCatching { host.session.requestAvatarPicks(selfId) }.getOrDefault(emptyList())
        loading = false
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(12.dp)
            .testTag("profile_screen"),
        contentAlignment = Alignment.TopCenter,
    ) {
        ThemedToolPanel(
            title = host.activeAccountLabel(),
            subtitle = stringResource(R.string.more_profile_subtitle),
            accentColor = cs.primary,
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedFlowActionRow(horizontalSpacing = 8.dp, verticalSpacing = 6.dp) {
                    ThemedChip(
                        selected = activeSubView == "2nd_life",
                        onClick = { host.subViews.select(ScreenSubViewRegistry.SCREEN_PROFILE, "2nd_life") },
                        label = { Text("2nd Life") },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("profile_tab_2nd_life"),
                    )
                    ThemedChip(
                        selected = activeSubView == "picks",
                        onClick = { host.subViews.select(ScreenSubViewRegistry.SCREEN_PROFILE, "picks") },
                        label = { Text("Picks") },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("profile_tab_picks"),
                    )
                }
                ThemedButton(
                    onClick = { host.openOwnProfile() },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("profile_open_editor_btn"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.profile_open_editor))
                }
            }

            if (loading) {
                SkeletonDetail(modifier = Modifier.fillMaxWidth())
            } else if (activeSubView == "picks") {
                if (picks.isEmpty()) {
                    LinkpointStateBlock(
                        kind = StateBlockKind.EMPTY,
                        title = "Picks",
                        message = stringResource(R.string.profile_picks_empty),
                        icon = Icons.Filled.AccountCircle,
                        modifier = Modifier.fillMaxWidth().testTag("profile_picks_empty"),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(picks, key = { it.pickId }) { pick ->
                            SafeListItem(
                                headlineContent = { Text(pick.name.ifBlank { "—" }, fontWeight = FontWeight.Medium) },
                                supportingContent = {
                                    Text(
                                        text = pick.pickId.toString(),
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                            )
                            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                        }
                    }
                }
            } else {
                val p = profile
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = cs.surfaceContainerLow,
                    border = BorderStroke(1.dp, cs.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Born: ${p?.bornOn?.takeIf { it.isNotBlank() } ?: "—"}",
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.primary,
                        )
                        Text(
                            text = p?.about?.takeIf { it.isNotBlank() } ?: "—",
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurface,
                        )
                        if (!p?.profileUrl.isNullOrBlank()) {
                            Text(
                                text = p.profileUrl,
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}
