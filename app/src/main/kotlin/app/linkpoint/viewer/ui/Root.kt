package app.linkpoint.viewer.ui

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.ViewSidebar
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.SwitchAccount
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.core.voice.VoiceSessionState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.LocalLargeTypeEnabled
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.effectiveFontScale
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LinkpointBadge
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.LinkpointSnackbarHost
import app.linkpoint.viewer.ui.components.LocalHapticsEnabled
import app.linkpoint.viewer.ui.components.LocalReduceMotionPreference
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import app.linkpoint.viewer.ui.components.LocalUiAudioFeedback
import app.linkpoint.viewer.ui.components.MasterAudioMuteButton
import app.linkpoint.viewer.ui.components.OverflowMenuAction
import app.linkpoint.viewer.ui.components.PredictiveBackDefaults
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.SkeletonDetail
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedOverflowActionMenu
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSegmentedSubViewBar
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.linkpointHeading
import app.linkpoint.viewer.ui.components.rememberPredictiveBackPreviewState
import app.linkpoint.viewer.ui.components.rememberReducedMotionEnabled
import app.linkpoint.viewer.ui.components.rememberUiAudioPerformer
import app.linkpoint.viewer.ui.crystal.TeleportModalSheet
import app.linkpoint.viewer.ui.crystal.localizedTeleportFailureNotice
import app.linkpoint.viewer.ui.logo.LinkpointLogo
import app.linkpoint.viewer.ui.logo.LinkpointLogoVariant
import app.linkpoint.viewer.update.UpdateGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun LinkpointApp(host: ViewerHost) {
    val paletteKey by host.palette.collectAsState()
    val layoutKey by host.layout.collectAsState()
    val hapticsEnabled by host.hapticFeedbackEnabled.collectAsState()
    val reduceMotionEnabled by host.reduceMotionEnabled.collectAsState()
    val uiEffects by host.uiEffectsState.collectAsState()
    val largeTypeEnabled by host.largeTypeEnabled.collectAsState()
    val customTheme by host.customTheme.collectAsState()
    val appLanguageTag by host.appLanguageTag.collectAsState()
    val systemLayoutDirection = LocalLayoutDirection.current
    val resolvedLayoutDirection = remember(appLanguageTag, systemLayoutDirection) {
        if (appLanguageTag.isBlank()) {
            systemLayoutDirection
        } else if (app.linkpoint.viewer.locale.AppLanguages.isRtl(appLanguageTag)) {
            LayoutDirection.Rtl
        } else {
            LayoutDirection.Ltr
        }
    }
    val windowPosture = rememberWindowPosture()
    val activePack = LayoutPacks.byKey(layoutKey)
    val uiAudioFeedback = remember(host, activePack.navChrome) {
        { sound: UiInteractionSound ->
            host.uiSounds.playInteraction(sound, activePack.navChrome)
        }
    }
    CompositionLocalProvider(
        LocalHapticsEnabled provides hapticsEnabled,
        LocalUiAudioFeedback provides uiAudioFeedback,
        LocalReduceMotionPreference provides reduceMotionEnabled,
        LocalLayoutDirection provides resolvedLayoutDirection,
        LocalWindowPosture provides windowPosture,
    ) {
        LinkpointTheme(
            palette = Palettes.byKey(paletteKey),
            layout = activePack,
            customTheme = customTheme,
            crtEffectsEnabled = uiEffects.crtEffectsEnabled,
            glassEffectsEnabled = uiEffects.glassEffectsEnabled,
            decorativeMotionAllowed = uiEffects.decorativeAnimationsEnabled,
            largeTypeEnabled = largeTypeEnabled,
            uiEffectsState = uiEffects,
        ) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                val state by host.session.state.collectAsState()
                val isInPip by host.isInPictureInPictureMode.collectAsState()
                val worldSession by host.worldSession.collectAsState()
                when {
                    worldSession != null -> PlanetScreen(host, worldSession!!, isInPip = isInPip)

                    state == ConnectionState.DISCONNECTED -> LoginScreen(host)

                    state == ConnectionState.CONNECTING || state == ConnectionState.LOGGING_OUT ->
                        ConnectingScreen(host, state)

                    else -> Main(host, state, isInPip)
                }
                if (worldSession == null && state != ConnectionState.DISCONNECTED && !isInPip) {
                    CrashDetectedDialog(host)
                }
                val mcpPending by host.mcpPendingApprovals.collectAsState()
                val activeTab by host.activeAppTab.collectAsState()
                val activeMore by host.activeMoreSubscreen.collectAsState()
                val activeStartupOverlay by host.activeStartupOverlay.collectAsState()
                val inOwnMcpCard =
                    (state == ConnectionState.DISCONNECTED && activeStartupOverlay == "MCP_AGENT") ||
                        (state != ConnectionState.DISCONNECTED && activeTab == "WORLD") ||
                        (state != ConnectionState.DISCONNECTED && activeTab == "MORE" && activeMore == "MCP_AGENT")
                if (worldSession == null && mcpPending.isNotEmpty() && !inOwnMcpCard && !isInPip) {
                    Box(
                        modifier =
                        Modifier
                            .fillMaxSize()
                            .safeAreaChromePadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        McpApprovalOverlayCard(
                            pending = mcpPending.first(),
                            queueCount = mcpPending.size,
                            onDecision = { id, choice -> host.resolveMcpApproval(id, choice) },
                            onKillSwitch = { host.triggerMcpKillSwitch("Global App Overlay") },
                            onExtend = { id -> host.extendMcpApproval(id) },
                            modifier = Modifier.widthIn(max = 460.dp),
                        )
                    }
                }
                if (worldSession == null && !isInPip) {
                    UpdateGate(host)
                }
            }
        }
    }
}

/**
 * Full-screen loading state shown while the session is connecting or
 * logging out: the canonical Linkpoint logo (animated, live-themed) with
 * the connection status — the in-app counterpart of the platform splash.
 */
@Composable
private fun ConnectingScreen(
    host: ViewerHost,
    state: ConnectionState,
) {
    val region by host.session.region.collectAsState()
    Column(
        Modifier
            .fillMaxSize()
            .safeAreaChromePadding()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        LinkpointLogo(
            modifier = Modifier.widthIn(max = 260.dp).fillMaxWidth(0.62f),
            variant = LinkpointLogoVariant.Full,
            bounded = false,
        )
        Spacer(Modifier.height(16.dp))
        LinkpointLoadingState(
            layout = LinkpointLoadingLayout.Inline,
            label =
            stringResource(
                if (state == ConnectionState.LOGGING_OUT) {
                    R.string.shell_root_logging_out
                } else {
                    R.string.shell_root_connecting
                },
            ),
            labelStyle = MaterialTheme.typography.titleMedium,
            labelColor = MaterialTheme.colorScheme.onBackground,
            contentPadding = PaddingValues(0.dp),
            modifier = Modifier.testTag("connecting_status_loader"),
        )
        val detail = region?.name ?: host.session.selfName
        if (!detail.isNullOrBlank()) {
            Text(
                detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(24.dp))
        ThemedButton(
            onClick = { host.cancelLogin() },
            modifier =
            Modifier
                .defaultMinSize(minWidth = 140.dp, minHeight = 48.dp)
                .testTag("connecting_cancel_button"),
            variant = ThemedButtonVariant.OUTLINED,
        ) {
            Text(stringResource(R.string.shell_login_cancel))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Main(
    host: ViewerHost,
    state: ConnectionState,
    isInPictureInPictureMode: Boolean = false,
) {
    val session = host.session
    val layout = LocalLinkpointLayout.current
    val windowPosture = LocalWindowPosture.current
    val windowWidthDp =
        with(LocalDensity.current) {
            LocalWindowInfo.current.containerSize.width
                .toDp()
        }
    val initialSplitEligible =
        resolveSplitCockpitMode(windowWidthDp.value, windowPosture) != SplitCockpitMode.NONE
    var destination by rememberSaveable { mutableStateOf(NavDestination.CHAT) }
    var returnDestination by rememberSaveable { mutableStateOf<NavDestination?>(null) }
    var zenMode by rememberSaveable { mutableStateOf(false) }
    var showAppearanceSheet by rememberSaveable { mutableStateOf(false) }
    var showBalanceDialog by rememberSaveable { mutableStateOf(false) }
    var splitPaneTab by rememberSaveable { mutableStateOf(SplitCockpitPane.CHAT) }
    var splitCockpitEnabled by rememberSaveable { mutableStateOf(true) }
    var splitCockpitAvailable by remember { mutableStateOf(initialSplitEligible) }

    val region by session.region.collectAsState()
    val balance by session.balance.collectAsState()
    val profileTarget by host.profileTarget.collectAsState()
    val inventoryShareTarget by host.inventoryShareTarget.collectAsState()
    val abuseReportTarget by host.abuseReportTarget.collectAsState()
    val snack = remember { SnackbarHostState() }
    val imTarget by host.imTarget.collectAsState()
    LaunchedEffect(imTarget) {
        if (imTarget != null) {
            val nav =
                resolveDeepLinkNavigation(
                    currentDestination = destination,
                    isSplitViewport = shouldRouteChatTriggerToDockedCockpit(destination, splitCockpitAvailable),
                )
            destination = nav.destination
            if (nav.enableSplitCockpit) {
                splitCockpitEnabled = true
                splitPaneTab = nav.splitPane ?: SplitCockpitPane.CHAT
            }
            if (nav.exitZenMode) zenMode = false
        }
    }
    val groupTarget by host.groupTarget.collectAsState()
    LaunchedEffect(groupTarget) {
        if (groupTarget != null) {
            val nav =
                resolveDeepLinkNavigation(
                    currentDestination = destination,
                    isSplitViewport = shouldRouteChatTriggerToDockedCockpit(destination, splitCockpitAvailable),
                )
            destination = nav.destination
            if (nav.enableSplitCockpit) {
                splitCockpitEnabled = true
                splitPaneTab = nav.splitPane ?: SplitCockpitPane.CHAT
            }
            if (nav.exitZenMode) zenMode = false
        }
    }
    val conferenceTarget by host.conferenceTarget.collectAsState()
    LaunchedEffect(conferenceTarget) {
        if (conferenceTarget != null) {
            val nav =
                resolveDeepLinkNavigation(
                    currentDestination = destination,
                    isSplitViewport = shouldRouteChatTriggerToDockedCockpit(destination, splitCockpitAvailable),
                )
            destination = nav.destination
            if (nav.enableSplitCockpit) {
                splitCockpitEnabled = true
                splitPaneTab = nav.splitPane ?: SplitCockpitPane.CHAT
            }
            if (nav.exitZenMode) zenMode = false
        }
    }
    val chatTabTarget by host.chatTabTarget.collectAsState()
    LaunchedEffect(chatTabTarget) {
        if (chatTabTarget != null) {
            destination = NavDestination.CHAT
            zenMode = false
        }
    }
    val debugTab by host.debugTab.collectAsState()
    LaunchedEffect(debugTab) {
        debugTab?.let { name ->
            NavDestination.fromRouteName(name)?.let { target ->
                if (target == NavDestination.RADAR) {
                    host.peopleHubTab.value = PeopleHubTab.NEARBY
                }
                destination = target
                if (target != NavDestination.WORLD) zenMode = false
            }
        }
    }
    val mcpTabReq by host.pendingTabNavigation.collectAsState()
    LaunchedEffect(mcpTabReq) {
        val req = mcpTabReq ?: return@LaunchedEffect
        NavDestination.fromRouteName(req.second)?.let { target ->
            if (target == NavDestination.RADAR) {
                host.peopleHubTab.value = PeopleHubTab.NEARBY
            }
            destination = target
            if (target != NavDestination.WORLD) zenMode = false
        }
        host.consumeTabNavigation(req.first)
    }
    val mcpZenReq by host.pendingZenModeRequest.collectAsState()
    LaunchedEffect(mcpZenReq) {
        val req = mcpZenReq ?: return@LaunchedEffect
        if (req.second && destination != NavDestination.WORLD) {
            destination = NavDestination.WORLD
        }
        zenMode = req.second
        host.consumeZenModeRequest(req.first)
    }
    LaunchedEffect(destination) {
        if (destination != NavDestination.WORLD && zenMode) zenMode = false
        if (destination != NavDestination.MORE && returnDestination != null) returnDestination = null
        host.reportAppTab(destination.toTelemetryTabName())
        if (destination != NavDestination.MORE) {
            host.reportMoreSubscreen(destination.toCompatMoreSubscreen())
        }
    }
    LaunchedEffect(zenMode) {
        host.reportZenMode(zenMode)
    }

    val context = LocalContext.current
    LaunchedEffect(session) {
        session.notices.collect { n ->
            when (n) {
                is ViewerNotice.Teleport -> Unit

                // Presented in branded TeleportModalSheet
                is ViewerNotice.Disconnected -> snack.showSnackbar("Disconnected: ${n.reason}")

                is ViewerNotice.Error -> {
                    if (session.teleportSession.value == null) {
                        snack.showSnackbar(
                            localizedTeleportFailureNotice(
                                context = context,
                                reasonCode = n.reasonCode,
                                fallbackText = n.text,
                            ),
                        )
                    }
                }
            }
        }
    }

    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by session.rlvaRestrictions.collectAsState()
    val privacyShield by host.privacyShieldState.collectAsState()
    val hideLocation =
        remember(rlvaEnabled, rlvaRestrictions, privacyShield.isActive) {
            privacyShield.effectiveHideLocation(
                rlvaHidesLocation = rlvaEnabled && !session.rlva.canShowLocation(),
            )
        }
    val regionTitle =
        if (hideLocation) {
            stringResource(R.string.shell_root_location_hidden)
        } else {
            region?.name ?: when (state) {
                ConnectionState.CONNECTED -> "—"
                ConnectionState.RECONNECTING -> stringResource(R.string.shell_root_reconnecting)
                else -> stringResource(R.string.shell_root_connecting)
            }
        }
    val formattedTitle = if (layout.uppercaseHeaders) regionTitle.uppercase() else regionTitle
    val residentSubtitle = session.selfName.orEmpty()
    val maskedBalanceLabel = stringResource(R.string.privacy_shield_masked_balance)
    val balanceText =
        remember(balance, privacyShield.isActive, maskedBalanceLabel) {
            privacyShield.formatBalance(balance, maskedBalanceLabel)
        }

    val keepWorldInBackground by host.keepWorldSceneInBackground.collectAsState()
    val appInForeground by host.appInForeground.collectAsState()
    val backgroundWorldTeardownActive by host.backgroundWorldTeardownActive.collectAsState()
    val releaseParkedWorldSignal by host.releaseParkedWorldSignal.collectAsState()
    val pendingMapRegionQuery by host.pendingMapRegionQuery.collectAsState()
    val pendingOpenEepEditor by host.pendingOpenEepEditor.collectAsState()
    var worldVisited by rememberSaveable { mutableStateOf(destination == NavDestination.WORLD) }
    var lastHandledReleaseSignal by remember { mutableLongStateOf(releaseParkedWorldSignal) }
    LaunchedEffect(destination) {
        val isWorld = destination == NavDestination.WORLD
        if (isWorld) worldVisited = true
        host.setWorldTabActive(isWorld)
    }
    DisposableEffect(host) {
        onDispose {
            host.setWorldTabActive(false)
        }
    }
    LaunchedEffect(releaseParkedWorldSignal) {
        if (releaseParkedWorldSignal != lastHandledReleaseSignal) {
            lastHandledReleaseSignal = releaseParkedWorldSignal
            if (destination != NavDestination.WORLD) {
                worldVisited = false
            }
        }
    }
    LaunchedEffect(pendingMapRegionQuery) {
        if (!pendingMapRegionQuery.isNullOrBlank()) {
            destination = NavDestination.MAP
        }
    }
    LaunchedEffect(pendingOpenEepEditor) {
        if (pendingOpenEepEditor) {
            destination = NavDestination.WORLD
        }
    }

    // movableContentOf moves the live WorldScreen (and its active 3D WorldRenderEngine) seamlessly
    // across all 12 destination swaps, split-cockpit toggles, layout packs, and rotations!
    // Render backend swaps (Filament <-> OpenGL ES) happen in-place inside WorldScreen so camera
    // pose, flight state, HUD layout, and open tools survive backend switches.
    val worldViewport =
        remember(host) {
            movableContentOf { isWorldVisible: Boolean, isZen: Boolean, toggleZen: () -> Unit, focusChat: () -> Unit ->
                val isSplitCockpitDocked = isWorldVisible && !isZen && splitCockpitAvailable && splitCockpitEnabled
                WorldScreen(
                    host = host,
                    isActive = isWorldVisible,
                    zenMode = isZen,
                    onToggleZen = toggleZen,
                    onFocusChat = focusChat,
                    onOpenGraphicsSettings = {
                        returnDestination = NavDestination.WORLD
                        host.openSettingsRequested.value = true
                        destination = NavDestination.MORE
                    },
                    onOpenMoreDestination = { moreScreen ->
                        returnDestination = NavDestination.WORLD
                        host.requestAppNavigation(moreScreen = moreScreen)
                        destination = NavDestination.MORE
                    },
                    onOpenWorldMap = {
                        returnDestination = NavDestination.WORLD
                        destination = NavDestination.MAP
                    },
                    isSplitCockpitDocked = isSplitCockpitDocked,
                    onOpenDockedPane = { pane ->
                        zenMode = false
                        splitCockpitEnabled = true
                        splitPaneTab = pane
                    },
                )
            }
        }

    // movableContentOf preserves each screen's internal state — and keeps WorldScreen's
    // Filament WorldRenderer alive — across ANY layout pack swap or orientation change!
    val activeContent =
        remember(host) {
            movableContentOf { currentDestination: NavDestination, isZen: Boolean, toggleZen: () -> Unit ->
                val autoPilot by session.autoPilot.collectAsState()
                val showFavoritesBarPref by host.showFavoritesBar.collectAsState()
                val rlvaEnabled by host.rlvaEnabled.collectAsState()
                val rlvaRestrictions by session.rlvaRestrictions.collectAsState()
                val showFavoritesBar =
                    remember(isZen, showFavoritesBarPref, rlvaEnabled, rlvaRestrictions) {
                        PlacesUiLogic.shouldShowFavoritesBar(
                            isZen = isZen,
                            showFavoritesBarPref = showFavoritesBarPref,
                            rlvaEnabled = rlvaEnabled,
                            canTeleportLandmark = session.rlva.canTeleportLandmark(),
                        )
                    }
                Box(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize()) {
                        if (showFavoritesBar) {
                            FavoritesBar(host = host)
                        }
                        if (shouldShowRootLovenseConsentBanner(isZen = isZen, destination = currentDestination)) {
                            LovenseConsentBanner(host)
                        }
                        val shellActiveMore by host.activeMoreSubscreen.collectAsState()
                        val shellActiveWorldTool by host.activeWorldToolName.collectAsState()
                        val shellActivePeopleHubTab by host.activePeopleHubTab.collectAsState()
                        val shellSubViewKey = resolveSubViewKey(
                            destination = currentDestination,
                            activeMoreSubscreen = shellActiveMore,
                            activeWorldToolName = shellActiveWorldTool,
                            activePeopleHubTab = shellActivePeopleHubTab,
                        )
                        if (!isZen) {
                            SubViewBarHost(
                                host = host,
                                screenKey = shellSubViewKey,
                            )
                        }
                        var containerOriginInWindow by remember { mutableStateOf(Offset.Zero) }
                        BoxWithConstraints(
                            Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .onGloballyPositioned { coords ->
                                    containerOriginInWindow = coords.positionInWindow()
                                },
                        ) {
                            val density = LocalDensity.current
                            val currentPosture = LocalWindowPosture.current
                            val currentWindowWidthDp =
                                with(density) {
                                    LocalWindowInfo.current.containerSize.width
                                        .toDp()
                                }
                            val splitMode = resolveSplitCockpitMode(currentWindowWidthDp.value, currentPosture)
                            val canSplit = splitMode != SplitCockpitMode.NONE || isSplitCockpitEligible(currentWindowWidthDp)
                            val (worldWeight, dockedWeight) = splitCockpitWeights(currentWindowWidthDp)
                            SideEffect { splitCockpitAvailable = canSplit }
                            val useSplitCockpit = currentDestination == NavDestination.WORLD && !isZen && canSplit && splitCockpitEnabled
                            val mountWorldViewport = shouldMountWorldViewport(
                                isWorldDestination = currentDestination == NavDestination.WORLD,
                                worldVisited = worldVisited,
                                keepWorldInBackground = keepWorldInBackground,
                                appInForeground = appInForeground,
                                backgroundWorldTeardownActive = backgroundWorldTeardownActive,
                            )
                            if (useSplitCockpit) {
                                val expandFullScreen: (() -> Unit)? =
                                    when {
                                        splitPaneTab.toDockedNavDestination() != null -> {
                                            val targetDest = splitPaneTab.toDockedNavDestination()!!
                                            { destination = targetDest }
                                        }

                                        splitPaneTab.toMoreSubscreenKey() != null -> {
                                            val moreKey = splitPaneTab.toMoreSubscreenKey()!!
                                            {
                                                returnDestination = NavDestination.WORLD
                                                host.requestAppNavigation(moreScreen = moreKey)
                                                destination = NavDestination.MORE
                                            }
                                        }

                                        else -> null
                                    }
                                when (splitMode) {
                                    SplitCockpitMode.TABLETOP -> {
                                        val hingeBounds = currentPosture.hingeBoundsPx
                                        val geometry =
                                            hingeBounds?.let { bounds ->
                                                with(density) {
                                                    computeHingeSplitGeometry(
                                                        containerOriginPx = containerOriginInWindow.y,
                                                        containerSizePx = constraints.maxHeight.toFloat(),
                                                        hingeStartPx = bounds.top.toFloat(),
                                                        hingeEndPx = bounds.bottom.toFloat(),
                                                        minHingeGapPx = DEFAULT_MIN_CREASE_GAP_DP.dp.toPx(),
                                                        minPaneSizePx = DEFAULT_MIN_PANE_SIZE_DP.dp.toPx(),
                                                    )
                                                }
                                            }
                                        val hingeGapDp =
                                            with(density) {
                                                geometry?.hingeGapPx?.toDp() ?: DEFAULT_MIN_CREASE_GAP_DP.dp
                                            }
                                        Column(Modifier.fillMaxSize()) {
                                            val topModifier =
                                                if (geometry != null) {
                                                    Modifier
                                                        .fillMaxWidth()
                                                        .height(with(density) { geometry.leadingSizePx.toDp() })
                                                } else {
                                                    Modifier.fillMaxWidth().weight(0.5f)
                                                }
                                            Box(topModifier) {
                                                if (mountWorldViewport) {
                                                    worldViewport(true, false, toggleZen) {
                                                        splitPaneTab = SplitCockpitPane.CHAT
                                                    }
                                                }
                                            }
                                            Box(
                                                Modifier
                                                    .fillMaxWidth()
                                                    .height(hingeGapDp)
                                                    .background(MaterialTheme.colorScheme.background)
                                                    .testTag("posture_hinge_spacer"),
                                            ) {
                                                HorizontalDivider(
                                                    color = MaterialTheme.colorScheme.outlineVariant,
                                                    modifier = Modifier.align(Alignment.TopCenter),
                                                )
                                                HorizontalDivider(
                                                    color = MaterialTheme.colorScheme.outlineVariant,
                                                    modifier = Modifier.align(Alignment.BottomCenter),
                                                )
                                            }
                                            AdaptiveSplitCockpitPane(
                                                host = host,
                                                selected = splitPaneTab,
                                                onSelect = { splitPaneTab = it },
                                                onCollapse = { splitCockpitEnabled = false },
                                                onExpandFullScreen = expandFullScreen,
                                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                            )
                                        }
                                    }

                                    SplitCockpitMode.BOOK -> {
                                        val hingeBounds = currentPosture.hingeBoundsPx
                                        val geometry =
                                            hingeBounds?.let { bounds ->
                                                with(density) {
                                                    computeHingeSplitGeometry(
                                                        containerOriginPx = containerOriginInWindow.x,
                                                        containerSizePx = constraints.maxWidth.toFloat(),
                                                        hingeStartPx = bounds.left.toFloat(),
                                                        hingeEndPx = bounds.right.toFloat(),
                                                        minHingeGapPx = DEFAULT_MIN_CREASE_GAP_DP.dp.toPx(),
                                                        minPaneSizePx = DEFAULT_MIN_PANE_SIZE_DP.dp.toPx(),
                                                    )
                                                }
                                            }
                                        val hingeGapDp =
                                            with(density) {
                                                geometry?.hingeGapPx?.toDp() ?: DEFAULT_MIN_CREASE_GAP_DP.dp
                                            }
                                        Row(Modifier.fillMaxSize()) {
                                            val leadingModifier =
                                                if (geometry != null) {
                                                    Modifier
                                                        .width(with(density) { geometry.leadingSizePx.toDp() })
                                                        .fillMaxHeight()
                                                } else {
                                                    Modifier.weight(0.5f).fillMaxHeight()
                                                }
                                            Box(leadingModifier) {
                                                if (mountWorldViewport) {
                                                    worldViewport(true, false, toggleZen) {
                                                        splitPaneTab = SplitCockpitPane.CHAT
                                                    }
                                                }
                                            }
                                            Box(
                                                Modifier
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
                                            AdaptiveSplitCockpitPane(
                                                host = host,
                                                selected = splitPaneTab,
                                                onSelect = { splitPaneTab = it },
                                                onCollapse = { splitCockpitEnabled = false },
                                                onExpandFullScreen = expandFullScreen,
                                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                            )
                                        }
                                    }

                                    SplitCockpitMode.WIDE_HORIZONTAL, SplitCockpitMode.NONE -> {
                                        val isWideTablet = currentWindowWidthDp >= SPLIT_COCKPIT_WIDE_WIDTH_DP
                                        Row(Modifier.fillMaxSize()) {
                                            Box(
                                                if (isWideTablet) {
                                                    Modifier.weight(0.64f).fillMaxHeight()
                                                } else {
                                                    Modifier.weight(worldWeight).fillMaxHeight()
                                                },
                                            ) {
                                                if (mountWorldViewport) {
                                                    worldViewport(true, false, toggleZen) {
                                                        splitPaneTab = SplitCockpitPane.CHAT
                                                    }
                                                }
                                            }
                                            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                            AdaptiveSplitCockpitPane(
                                                host = host,
                                                selected = splitPaneTab,
                                                onSelect = { splitPaneTab = it },
                                                onCollapse = { splitCockpitEnabled = false },
                                                onExpandFullScreen = expandFullScreen,
                                                modifier =
                                                if (isWideTablet) {
                                                    Modifier.weight(0.36f).fillMaxHeight()
                                                } else {
                                                    Modifier.weight(dockedWeight).fillMaxHeight()
                                                },
                                            )
                                        }
                                    }
                                }
                            } else {
                                Box(Modifier.fillMaxSize()) {
                                    if (currentDestination != NavDestination.WORLD && mountWorldViewport) {
                                        worldViewport(false, false, toggleZen) { destination = NavDestination.CHAT }
                                    }
                                    when (currentDestination) {
                                        NavDestination.CHAT -> {
                                            ChatScreen(host)
                                        }

                                        NavDestination.FRIENDS -> {
                                            PeopleHubScreen(host)
                                        }

                                        NavDestination.RADAR -> {
                                            RadarScreen(host)
                                        }

                                        NavDestination.MAP -> {
                                            MapScreen(host)
                                        }

                                        NavDestination.WORLD -> {
                                            if (mountWorldViewport) {
                                                worldViewport(true, isZen, toggleZen) { destination = NavDestination.CHAT }
                                            }
                                            if (!isZen && canSplit && !splitCockpitEnabled) {
                                                val isTabletopSplit = splitMode == SplitCockpitMode.TABLETOP
                                                ThemedHudChip(
                                                    label = stringResource(R.string.shell_root_split_cockpit_label),
                                                    icon =
                                                    if (isTabletopSplit) {
                                                        Icons.Filled.KeyboardArrowUp
                                                    } else {
                                                        Icons.AutoMirrored.Filled.ViewSidebar
                                                    },
                                                    onClick = { splitCockpitEnabled = true },
                                                    accessibilityLabel =
                                                    stringResource(
                                                        if (isTabletopSplit) {
                                                            R.string.shell_root_open_bottom_cockpit
                                                        } else {
                                                            R.string.shell_root_open_split_cockpit
                                                        },
                                                    ),
                                                    modifier =
                                                    Modifier
                                                        .align(
                                                            if (isTabletopSplit) {
                                                                Alignment.BottomCenter
                                                            } else {
                                                                Alignment.CenterEnd
                                                            },
                                                        )
                                                        .padding(8.dp)
                                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                        .testTag("split_cockpit_expand"),
                                                )
                                            }
                                        }

                                        NavDestination.INVENTORY -> {
                                            InventoryScreen(host)
                                        }

                                        NavDestination.OUTFITS -> {
                                            OutfitsAppearanceScreen(host)
                                        }

                                        NavDestination.OBJECTS -> {
                                            Box(Modifier.fillMaxSize().padding(12.dp)) { AreaSearchPanel(host = host) }
                                        }

                                        NavDestination.PARCEL -> {
                                            ParcelAdminScreen(host)
                                        }

                                        NavDestination.TRANSACTIONS -> {
                                            TransactionsScreen(host)
                                        }

                                        NavDestination.MUTE_LIST -> {
                                            BlockedListScreen(host)
                                        }

                                        NavDestination.MORE -> {
                                            MoreScreen(
                                                host = host,
                                                returnDestination = returnDestination,
                                                onReturnToDestination = { target ->
                                                    destination = target
                                                    returnDestination = null
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        ErrorRecoveryModal(
                            host,
                            onNavigateFallback = { destination = it },
                        )
                    }
                    val recentTeleportLocations by host.recentTeleportLocations.collectAsState()
                    TeleportModalSheet(
                        session = session,
                        modifier = Modifier.align(Alignment.TopCenter),
                        recentLocations = recentTeleportLocations,
                        onSelectRecentLocation = { host.teleportToHistoryLocation(it) },
                        onClearRecentHistory = { host.clearRecentTeleportLocations() },
                        onRaiseMaturityAndRetry = { host.raiseAccountMaturityAndRetryTeleport() },
                        onOpenMaturitySettings = {
                            session.cancelTeleportSession()
                            host.openSettingsTargetKey.value = SETTINGS_MATURITY_PANEL_KEY
                            host.openSettingsRequested.value = true
                            destination = NavDestination.MORE
                        },
                    )
                    if (shouldShowRootAutoPilotChip(isZen = isZen, destination = currentDestination)) {
                        AutoPilotFloatingChip(
                            autoPilot = autoPilot,
                            onStop = { session.stopAutoPilot("Auto-Pilot stopped") },
                            modifier = Modifier.align(Alignment.TopCenter),
                        )
                    }
                    SystemDialogSheetHost(
                        host = host,
                        modifier = Modifier.align(Alignment.BottomCenter),
                        isZen = isZen,
                        renderPaymentModal = { target ->
                            LindenPaymentModal(
                                host = host,
                                target = target,
                                onDismiss = host::dismissPaymentModal,
                            )
                        },
                    )
                }
            }
        }

    val zenBackPreviewState = rememberPredictiveBackPreviewState()
    val zenReducedMotion = rememberReducedMotionEnabled()
    val automationBanner by host.automationBannerState.collectAsState()
    val automationStopLabel = stringResource(R.string.quick_routines_stop_button)
    val automationUndoLabel = stringResource(R.string.automation_undo_button)

    LaunchedEffect(automationBanner?.executionId, automationBanner?.isRunning) {
        val current = automationBanner ?: return@LaunchedEffect
        if (current.isRunning) {
            val _ = app.linkpoint.viewer.ui.components.showUndoSnackbar(
                hostState = snack,
                message = current.message,
                undoLabel = automationStopLabel,
                onUndo = { host.stopQuickRoutine() },
            )
        } else if (current.canUndo) {
            val _ = app.linkpoint.viewer.ui.components.showUndoSnackbar(
                hostState = snack,
                message = current.message,
                undoLabel = automationUndoLabel,
                onUndo = { host.undoLastAutomationExecution() },
            )
        }
    }

    CompositionLocalProvider(LocalSnackbarHostState provides snack) {
        PredictiveBackHandler(enabled = zenMode && destination == NavDestination.WORLD) { progressFlow ->
            try {
                progressFlow.collect { event ->
                    zenBackPreviewState.onEvent(
                        event = event,
                        reducedMotion = zenReducedMotion,
                    )
                }
                zenMode = false
                zenBackPreviewState.onCompleted()
            } catch (e: CancellationException) {
                zenBackPreviewState.onCancelled(reducedMotion = zenReducedMotion)
                throw e
            }
        }

        Box(Modifier.fillMaxSize()) {
            if (isInPictureInPictureMode && destination == NavDestination.WORLD) {
                // Chrome-free Picture-in-Picture 3D viewport preserving the live WorldSurfaceView
                // and Filament WorldRenderEngine via movableContentOf.
                worldViewport(true, true, { zenMode = false }) { destination = NavDestination.CHAT }
            } else if (zenMode && destination == NavDestination.WORLD) {
                val zenChromePreviewAlpha = PredictiveBackDefaults.computeZenChromePreviewAlpha(
                    progress = zenBackPreviewState.progress,
                    reducedMotion = zenReducedMotion,
                )
                Box(Modifier.fillMaxSize()) {
                    Scaffold(
                        snackbarHost = { LinkpointSnackbarHost(snack) },
                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    ) { pad ->
                        Column(Modifier.keyboardSafeScaffoldBody(pad)) {
                            ErrorRecoveryBanner(host, modifier = Modifier.safeTopBarPadding())
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                activeContent(destination, true) { zenMode = false }
                            }
                        }
                    }
                    if (zenChromePreviewAlpha > 0f) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = zenChromePreviewAlpha }
                                .testTag("zen_exit_chrome_preview"),
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.92f),
                                tonalElevation = 4.dp,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .safeTopBarPadding()
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = formattedTitle,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.92f),
                                tonalElevation = 6.dp,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .safeBottomBarPadding()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.SpaceAround,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    NavDestination.COMPACT_ITEMS.forEach { dest ->
                                        Text(
                                            text = stringResource(dest.labelRes),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (dest == destination) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                val unreadChatCount = rememberChatUnreadCount(session = session, selectedDestination = destination)
                val chatUnread by session.chatUnreadState.collectAsState()
                val unreadNotices by session.unreadNoticeCount.collectAsState()
                val pendingOffers by session.offers.collectAsState()
                val destinationBadges =
                    remember(
                        chatUnread,
                        unreadChatCount,
                        unreadNotices,
                        pendingOffers.size,
                    ) {
                        mapOf(
                            NavDestination.CHAT to maxOf(chatUnread.totalCount, unreadChatCount),
                            NavDestination.FRIENDS to (unreadNotices + pendingOffers.size),
                        )
                    }
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val isWide = maxWidth >= 680.dp
                    val isConnected = state == ConnectionState.CONNECTED
                    val onOpenBalancePill: () -> Unit = {
                        if (isConnected) {
                            val _ = runConnectedSessionAction(session) {
                                session.refreshBalance()
                            }
                        }
                        showBalanceDialog = true
                    }
                    val performUiAudio = rememberUiAudioPerformer()
                    val isSplitCockpitOpen =
                        destination == NavDestination.WORLD &&
                            !zenMode &&
                            splitCockpitAvailable &&
                            splitCockpitEnabled
                    val handleSelectDestination: (NavDestination) -> Unit = { tapped ->
                        val resolved =
                            resolveShellDestinationSelection(
                                tapped = tapped,
                                currentDestination = destination,
                                currentSplitPane = splitPaneTab,
                                isSplitCockpitOpen = isSplitCockpitOpen,
                            )
                        if (resolved.destination != destination || resolved.splitPaneTab != splitPaneTab) {
                            performUiAudio(UiInteractionSound.TAB_SWITCH)
                        }
                        destination = resolved.destination
                        splitPaneTab = resolved.splitPaneTab
                    }
                    val chromeState =
                        ShellChromeState(
                            title = formattedTitle,
                            subtitle = residentSubtitle,
                            balance = balanceText,
                            isWide = isWide,
                            snack = snack,
                            host = host,
                            destinationBadges = destinationBadges,
                            onOpenBalance = onOpenBalancePill,
                            onOpenMyProfile = host::openOwnProfile,
                            onOpenAppearance = { showAppearanceSheet = true },
                            onLogout = host::logout,
                            selectedDestination = destination,
                            onSelectDestination = handleSelectDestination,
                            dockedDestination = if (isSplitCockpitOpen) splitPaneTab.toDockedNavDestination() else null,
                        )
                    val shellBody: @Composable () -> Unit = {
                        activeContent(destination, false) { zenMode = !zenMode }
                    }
                    LinkpointNavChromeShell(
                        navChrome = layout.navChrome,
                        state = chromeState,
                        content = shellBody,
                    )
                }
            }
            if (!isInPictureInPictureMode) {
                AlertToastHost(
                    host = host,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
                if (privacyShield.screenshotNoticeVisible && !privacyShield.isActive) {
                    PrivacyShieldScreenshotBanner(
                        onEnablePrivacyShield = { host.setPrivacyShieldManualEnabled(true) },
                        onDismiss = host::dismissPrivacyShieldScreenshotNotice,
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }
            }
        }

        if (!isInPictureInPictureMode && showAppearanceSheet) {
            AppearanceBottomSheet(host = host, onDismiss = { showAppearanceSheet = false })
        }
        if (!isInPictureInPictureMode && showBalanceDialog) {
            BalanceAndPaymentsDialog(host = host, onDismiss = { showBalanceDialog = false })
        }
        if (!isInPictureInPictureMode) {
            profileTarget?.let { (id, name) ->
                ProfileDialog(
                    host = host,
                    id = id,
                    name = name,
                    onDismiss = host::dismissProfile,
                )
            }
            abuseReportTarget?.let { target ->
                ReportAbuseDialog(
                    host = host,
                    target = target,
                    onDismiss = host::dismissAbuseReport,
                )
            }
            inventoryShareTarget?.let { target ->
                InventorySharePickerSheet(
                    host = host,
                    target = target,
                    onDismiss = host::dismissInventorySharePicker,
                )
            }
            ExternalTeleportConfirmDialog(host)
            UriChatCommandConfirmDialog(host)
            UriGroupInspectorDialog(host)
            UriParcelInspectorDialog(host)
        }
        val showNotificationDrawer by host.notificationDrawerOpen.collectAsState()
        if (showNotificationDrawer) {
            NotificationCenterDrawer(
                host = host,
                onDismiss = host::closeNotificationDrawer,
                onOpenNotificationSettings = {
                    host.closeNotificationDrawer()
                    host.openSettingsTargetKey.value = SETTINGS_NOTIFICATIONS_PANEL_KEY
                    host.openSettingsRequested.value = true
                    destination = NavDestination.MORE
                },
            )
        }
        val showPlacesDrawer by host.placesDrawerOpen.collectAsState()
        if (shouldShowRootPlacesDrawerOverlay(placesDrawerOpen = showPlacesDrawer, destination = destination)) {
            PlacesDrawer(
                host = host,
                onDismiss = host::closePlacesDrawer,
            )
        }
        SimulatorAlertModalDialog(host)
        LoadUrlCautionModal(host)
        InboundShareDestinationSheet(host)
    }
}

@Composable
private fun UriChatCommandConfirmDialog(host: ViewerHost) {
    val pending by host.pendingChatCommandPrompt.collectAsState()
    val cmd = pending ?: return
    val cs = MaterialTheme.colorScheme

    ThemedDialog(
        title = stringResource(R.string.uri_chat_confirm_title),
        subtitle = stringResource(R.string.uri_chat_confirm_subtitle, cmd.channel),
        accentColor = cs.primary,
        onDismissRequest = host::dismissPendingChatCommand,
        modifier = Modifier.testTag("uri_chat_command_confirm_dialog"),
        dismissButton = {
            ThemedButton(
                onClick = host::dismissPendingChatCommand,
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("uri_chat_command_cancel"),
            ) {
                Text(stringResource(R.string.shell_login_cancel))
            }
        },
        confirmButton = {
            ThemedButton(
                onClick = host::confirmPendingChatCommand,
                variant = ThemedButtonVariant.PRIMARY,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("uri_chat_command_confirm"),
            ) {
                Text(stringResource(R.string.uri_chat_confirm_send))
            }
        },
    ) {
        Text(
            text = stringResource(R.string.uri_chat_confirm_body, cmd.channel),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
        )
        Surface(
            shape = LocalLinkpointLook.current.cardShape,
            color = cs.surfaceContainerLowest,
            border = BorderStroke(1.dp, cs.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = cmd.message,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurface,
                modifier = Modifier.padding(12.dp),
            )
        }
    }
}

@Composable
private fun UriGroupInspectorDialog(host: ViewerHost) {
    val state by host.groupInspectorState.collectAsState()
    val current = state ?: return
    val myGroups by host.session.groups.collectAsState()
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    var joining by remember(current) { mutableStateOf(false) }

    when (current) {
        is app.linkpoint.viewer.UriGroupInspectorState.Loading -> {
            ThemedDialog(
                title = stringResource(R.string.uri_group_inspector_title),
                subtitle = current.groupId.toString(),
                accentColor = cs.primary,
                onDismissRequest = host::dismissGroupInspector,
                modifier = Modifier.testTag("uri_group_inspector_dialog"),
            ) {
                val loadingText = stringResource(R.string.uri_group_inspector_loading)
                Text(
                    text = loadingText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                )
                SkeletonDetail(
                    contentDescription = loadingText,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        is app.linkpoint.viewer.UriGroupInspectorState.Error -> {
            ThemedDialog(
                title = stringResource(R.string.uri_group_inspector_title),
                subtitle = current.groupId.toString(),
                accentColor = cs.error,
                onDismissRequest = host::dismissGroupInspector,
                modifier = Modifier.testTag("uri_group_inspector_dialog"),
                confirmButton = {
                    ThemedButton(
                        onClick = host::dismissGroupInspector,
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(stringResource(R.string.uri_dialog_close))
                    }
                },
            ) {
                Text(
                    text = current.message.ifBlank { stringResource(R.string.uri_group_inspector_unavailable) },
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.error,
                )
            }
        }

        is app.linkpoint.viewer.UriGroupInspectorState.Loaded -> {
            val profile = current.profile
            val isMember = myGroups.any { it.id == profile.groupId }
            ThemedDialog(
                title = profile.name.ifBlank { stringResource(R.string.uri_group_inspector_title) },
                subtitle =
                buildString {
                    append("${profile.memberCount} members · ${profile.roleCount} roles · ")
                    append(if (profile.openEnrollment) "Open enrollment" else "Invite only")
                    append(if (profile.membershipFee > 0) " · Fee: L$${profile.membershipFee}" else " · Free")
                },
                accentColor = cs.primary,
                onDismissRequest = host::dismissGroupInspector,
                modifier = Modifier.testTag("uri_group_inspector_dialog"),
                confirmButton = {
                    if (isMember) {
                        ThemedButton(
                            onClick = {
                                host.groupTarget.value = profile.groupId to profile.name
                                host.dismissGroupInspector()
                            },
                            variant = ThemedButtonVariant.PRIMARY,
                            modifier =
                            Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("uri_group_inspector_chat"),
                        ) {
                            Text(stringResource(R.string.commerce_grid_search_group_chat))
                        }
                    } else if (profile.openEnrollment) {
                        ThemedButton(
                            enabled = !joining,
                            variant = ThemedButtonVariant.PRIMARY,
                            onClick = {
                                scope.launch {
                                    joining = true
                                    val result = runCatching { host.session.joinGroup(profile.groupId) }
                                    val failure = result.exceptionOrNull()
                                    if (failure is kotlinx.coroutines.CancellationException) throw failure
                                    joining = false
                                    if (result.getOrDefault(false)) {
                                        host.dismissGroupInspector()
                                    }
                                }
                            },
                            modifier =
                            Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("uri_group_inspector_join"),
                        ) {
                            Text(
                                if (profile.membershipFee > 0) {
                                    stringResource(R.string.uri_group_inspector_join_fee, profile.membershipFee)
                                } else {
                                    stringResource(R.string.uri_group_inspector_join)
                                },
                            )
                        }
                    } else {
                        ThemedButton(
                            onClick = {},
                            enabled = false,
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        ) {
                            Text(stringResource(R.string.uri_group_inspector_invite_only))
                        }
                    }
                },
            ) {
                Text(
                    text = profile.charter.ifBlank { stringResource(R.string.uri_group_inspector_no_charter) },
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurface,
                )
            }
        }
    }
}

@Composable
internal fun UriParcelInspectorDialog(host: ViewerHost) {
    val state by host.parcelInspectorState.collectAsState()
    val current = state ?: return
    val cs = MaterialTheme.colorScheme

    when (current) {
        is app.linkpoint.viewer.UriParcelInspectorState.Loading -> {
            ThemedDialog(
                title = stringResource(R.string.uri_parcel_inspector_title),
                subtitle = current.parcelId.toString(),
                accentColor = cs.primary,
                onDismissRequest = host::dismissParcelInspector,
                modifier = Modifier.testTag("uri_parcel_inspector_dialog"),
            ) {
                val loadingText = stringResource(R.string.uri_parcel_inspector_loading)
                Text(
                    text = loadingText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                )
                SkeletonDetail(
                    contentDescription = loadingText,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        is app.linkpoint.viewer.UriParcelInspectorState.Error -> {
            ThemedDialog(
                title = stringResource(R.string.uri_parcel_inspector_title),
                subtitle = current.parcelId.toString(),
                accentColor = cs.error,
                onDismissRequest = host::dismissParcelInspector,
                modifier = Modifier.testTag("uri_parcel_inspector_dialog"),
                confirmButton = {
                    ThemedButton(
                        onClick = host::dismissParcelInspector,
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(stringResource(R.string.uri_dialog_close))
                    }
                },
            ) {
                Text(
                    text = current.message.ifBlank { stringResource(R.string.uri_parcel_inspector_unavailable) },
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.error,
                )
            }
        }

        is app.linkpoint.viewer.UriParcelInspectorState.Loaded -> {
            val info = current.info
            ThemedDialog(
                title = info.name.ifBlank { stringResource(R.string.uri_parcel_inspector_title) },
                subtitle =
                buildString {
                    append(info.simName.ifBlank { "Region ${info.gridX}, ${info.gridY}" })
                    append(" (${info.localX.toInt()}, ${info.localY.toInt()}, ${info.localZ.toInt()})")
                    append(" · ${info.maturityLabel}")
                },
                accentColor = cs.primary,
                onDismissRequest = host::dismissParcelInspector,
                modifier = Modifier.testTag("uri_parcel_inspector_dialog"),
            ) {
                Text(
                    text =
                    info.description.ifBlank {
                        stringResource(
                            R.string.uri_parcel_inspector_no_description,
                        )
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurface,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (info.ownerId != app.linkpoint.core.net.Messages.NULL_UUID) {
                        ThemedButton(
                            onClick = {
                                val ownerId = info.ownerId
                                val ownerName = host.session.knownName(ownerId).orEmpty()
                                host.dismissParcelInspector()
                                host.openProfile(ownerId, ownerName)
                            },
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier =
                            Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("uri_parcel_inspector_owner"),
                        ) {
                            Text(stringResource(R.string.commerce_grid_search_owner_profile))
                        }
                    }
                    ThemedButton(
                        onClick = {
                            val dest =
                                app.linkpoint.core.tools.SlurlDestination(
                                    region = info.simName,
                                    x = info.localX.toInt().coerceIn(0, 255),
                                    y = info.localY.toInt().coerceIn(0, 255),
                                    z = info.localZ.toInt().coerceIn(0, 4095),
                                )
                            host.dismissParcelInspector()
                            host.openLocationOnMap(dest)
                        },
                        enabled = info.simName.isNotBlank(),
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("uri_parcel_inspector_show_on_map"),
                    ) {
                        Text(stringResource(R.string.commerce_grid_search_show_on_map))
                    }
                    if (info.simName.isNotBlank() || info.regionHandle != 0L) {
                        ThemedButton(
                            onClick = {
                                host.dismissParcelInspector()
                                if (info.simName.isNotBlank()) {
                                    val dest =
                                        app.linkpoint.core.tools.SlurlDestination(
                                            region = info.simName,
                                            x = info.localX.toInt().coerceIn(0, 255),
                                            y = info.localY.toInt().coerceIn(0, 255),
                                            z = info.localZ.toInt().coerceIn(0, 4095),
                                        )
                                    host.pendingTeleportPrompt.value = dest
                                } else {
                                    host.teleportToParcel(info.parcelId)
                                }
                            },
                            variant = ThemedButtonVariant.PRIMARY,
                            modifier =
                            Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("uri_parcel_inspector_teleport"),
                        ) {
                            Text(stringResource(R.string.shell_root_teleport))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExternalTeleportConfirmDialog(host: ViewerHost) {
    val pending by host.pendingTeleportPrompt.collectAsState()
    val dest = pending ?: return
    val cs = MaterialTheme.colorScheme
    val sessionState by host.session.state.collectAsState()
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by host.session.rlvaRestrictions.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val canTeleportLocation = remember(rlvaEnabled, rlvaRestrictions) {
        !rlvaEnabled || host.session.rlva.canTeleportLocation()
    }
    val canTeleport = PlacesUiLogic.canExecuteLocationTeleport(
        connectionState = sessionState,
        rlvaEnabled = rlvaEnabled,
        canTeleportLocation = canTeleportLocation,
    )
    var savedToRecent by remember(dest) { mutableStateOf(false) }

    ThemedDialog(
        title = stringResource(R.string.shell_root_teleport_to_slurl),
        subtitle =
        dest.gridHost?.let {
            stringResource(R.string.shell_root_external_link_host, it)
        } ?: stringResource(R.string.shell_root_external_link),
        accentColor = cs.primary,
        onDismissRequest = host::dismissPendingTeleport,
        modifier = Modifier.testTag("external_teleport_confirm_dialog"),
        dismissButton = {
            ThemedButton(
                onClick = host::dismissPendingTeleport,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("external_teleport_cancel"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Text(stringResource(R.string.shell_login_cancel))
            }
        },
        confirmButton = {
            ThemedButton(
                onClick = host::confirmPendingTeleport,
                enabled = canTeleport,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("external_teleport_confirm"),
            ) {
                Text(stringResource(R.string.shell_root_teleport))
            }
        },
    ) {
        Text(
            text = dest.toDisplayLabel(),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = cs.primary,
        )
        if (!dest.gridHost.isNullOrBlank()) {
            Text(
                text = stringResource(R.string.shell_root_grid_host, dest.gridHost.orEmpty()),
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
            )
        }
        Text(
            text = stringResource(R.string.shell_root_an_external_link_requested_an),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
        )
        if (!isConnected) {
            Text(
                text = stringResource(R.string.shell_root_teleport_blocked_disconnected),
                style = MaterialTheme.typography.bodySmall,
                color = cs.error,
                modifier = Modifier.testTag("external_teleport_blocked_reason"),
            )
        } else if (!canTeleportLocation) {
            Text(
                text = stringResource(R.string.shell_root_teleport_blocked_rlva),
                style = MaterialTheme.typography.bodySmall,
                color = cs.error,
                modifier = Modifier.testTag("external_teleport_blocked_reason"),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedButton(
                onClick = {
                    host.dismissPendingTeleport()
                    host.openLocationOnMap(dest)
                },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("external_teleport_open_map"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Text(
                    text = stringResource(R.string.shell_root_teleport_open_map),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ThemedButton(
                onClick = {
                    host.saveLandmarkDestination(dest)
                    savedToRecent = true
                },
                enabled = !savedToRecent,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("external_teleport_save_recent"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Text(
                    text = stringResource(
                        if (savedToRecent) {
                            R.string.shell_root_teleport_saved_recent
                        } else {
                            R.string.shell_root_teleport_save_recent
                        },
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

internal fun shouldCollapseHeaderActions(
    screenWidthDp: Int,
    fontScale: Float,
    largeTypeEnabled: Boolean = false,
): Boolean = screenWidthDp < 420 || effectiveFontScale(fontScale, largeTypeEnabled) > 1.3f

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun HeaderActionIcons(
    balance: String,
    onOpenBalance: () -> Unit,
    onOpenMyProfile: () -> Unit,
    onOpenAppearance: () -> Unit,
    onLogout: () -> Unit,
    host: ViewerHost? = null,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val density = LocalDensity.current
    val performUiAudio = rememberUiAudioPerformer()
    val largeTypeEnabled = LocalLargeTypeEnabled.current
    val windowWidthDp =
        with(density) {
            LocalWindowInfo.current.containerSize.width
                .toDp()
                .value
                .toInt()
        }
    val collapseSecondary = shouldCollapseHeaderActions(windowWidthDp, density.fontScale, largeTypeEnabled)
    var showAccountHub by rememberSaveable { mutableStateOf(false) }
    var showAltSwitcher by rememberSaveable { mutableStateOf(false) }
    var showPresenceDialog by rememberSaveable { mutableStateOf(false) }
    var showLogoutConfirm by rememberSaveable { mutableStateOf(false) }
    var showVoiceControls by rememberSaveable { mutableStateOf(false) }

    // Anchor 0: Global Master Audio Mute toggle (first header action across all NavChrome shells)
    if (host != null) {
        val audioSettings by host.audioSettings.collectAsState()
        MasterAudioMuteButton(
            muted = audioSettings.masterMuted,
            onToggle = host::toggleMasterMute,
            modifier =
            Modifier
                .padding(end = 2.dp)
                .testTag("topbar_master_mute_button"),
        )
    }

    var voiceStatusLabel: String? = null
    var voiceIcon = Icons.Filled.RecordVoiceOver
    if (host != null) {
        val voice = host.session.voice
        val voiceState by voice.state.collectAsState()
        val voiceParticipants by voice.participants.collectAsState()
        val voiceMicMuted by voice.microphoneMuted.collectAsState()
        val voiceListenOnly by voice.listenOnly.collectAsState()
        val voiceModeratorMuted by voice.moderatorMuted.collectAsState()
        val voicePttEnabled by voice.pttEnabled.collectAsState()
        val voicePttActive by voice.pttActive.collectAsState()
        val activeCallLabel by host.session.activeVoiceChannelLabel.collectAsState()
        val activeSpeakers = voiceParticipants.values.count { it.speaking }
        val resolvedLabel = when (voiceState) {
            VoiceSessionState.IDLE, VoiceSessionState.CLOSED ->
                stringResource(R.string.social_voice_pill_idle)

            VoiceSessionState.CONNECTING ->
                stringResource(R.string.social_voice_pill_joining)

            VoiceSessionState.CLOSING ->
                stringResource(R.string.social_voice_pill_leaving)

            VoiceSessionState.FAILED ->
                stringResource(R.string.social_voice_pill_error)

            VoiceSessionState.CONNECTED -> when {
                !activeCallLabel.isNullOrBlank() -> activeCallLabel.orEmpty()
                voiceModeratorMuted -> stringResource(R.string.social_voice_pill_mod_muted)
                voiceListenOnly -> stringResource(R.string.social_voice_pill_listen_only)
                voicePttEnabled && !voicePttActive -> stringResource(R.string.social_voice_pill_ptt)
                activeSpeakers > 0 -> stringResource(R.string.social_voice_pill_live_count, activeSpeakers)
                voiceMicMuted -> stringResource(R.string.social_voice_pill_muted)
                else -> stringResource(R.string.social_voice_pill_live)
            }
        }
        voiceStatusLabel = resolvedLabel
        voiceIcon = when (voiceState) {
            VoiceSessionState.CONNECTED -> when {
                !activeCallLabel.isNullOrBlank() -> Icons.Filled.Call

                voiceMicMuted || voiceListenOnly || voiceModeratorMuted ||
                    (voicePttEnabled && !voicePttActive) -> Icons.Filled.MicOff

                else -> Icons.Filled.Mic
            }

            VoiceSessionState.CONNECTING -> Icons.Filled.GraphicEq

            else -> Icons.Filled.RecordVoiceOver
        }
        if (!collapseSecondary) {
            val voiceIsLive = voiceState == VoiceSessionState.CONNECTED &&
                !voiceMicMuted && !voiceListenOnly && !voiceModeratorMuted &&
                (!voicePttEnabled || voicePttActive)
            val voiceIsFailed = voiceState == VoiceSessionState.FAILED
            val voiceCd = stringResource(R.string.shell_root_voice_status_cd)
            val voiceContainerColor = when {
                voiceIsLive -> cs.primaryContainer
                voiceIsFailed -> cs.errorContainer
                else -> cs.surface
            }
            val voiceBorderColor = when {
                voiceIsLive -> cs.primary
                voiceIsFailed -> cs.error
                else -> cs.outlineVariant
            }
            val voiceIconTint = when {
                voiceIsLive -> cs.onPrimaryContainer
                voiceIsFailed -> cs.onErrorContainer
                else -> cs.onSurfaceVariant
            }
            val voiceShape = MaterialTheme.shapes.medium
            Box(
                modifier =
                Modifier
                    .padding(end = 2.dp)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .clip(voiceShape)
                    .background(voiceContainerColor, voiceShape)
                    .border(BorderStroke(1.dp, voiceBorderColor), voiceShape)
                    .clickable(
                        role = Role.Button,
                        onClick = { showVoiceControls = true },
                    ).semantics(mergeDescendants = true) {
                        contentDescription = voiceCd
                        stateDescription = resolvedLabel
                    }.testTag("topbar_voice_status_button"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = voiceIcon,
                    contentDescription = null,
                    tint = voiceIconTint,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }

    // Anchor 1: Compact L$ Balance pill
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = lp.hudScrim,
        border = BorderStroke(1.dp, cs.primary),
        modifier =
        Modifier
            .padding(end = 2.dp)
            .minimumInteractiveComponentSize()
            .clip(MaterialTheme.shapes.extraLarge)
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.shell_root_refresh_balance),
                onClick = {
                    performUiAudio(UiInteractionSound.BUTTON_TAP)
                    onOpenBalance()
                },
            ).testTag("topbar_balance_pill"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = balance,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = cs.primary,
                maxLines = 1,
            )
        }
    }

    val presenceStatus =
        if (host != null) {
            host.session.presenceConfig
                .collectAsState()
                .value.status
        } else {
            PresenceStatus.ONLINE
        }
    val presenceDotColor =
        when (presenceStatus) {
            PresenceStatus.ONLINE -> cs.primary
            PresenceStatus.AWAY -> cs.tertiary
            PresenceStatus.BUSY -> cs.error
        }

    if (collapseSecondary) {
        val unreadCount =
            if (host != null) {
                host.session.unreadNotificationCount
                    .collectAsState()
                    .value
            } else {
                0
            }
        val teleportHistory =
            host
                ?.session
                ?.teleportHistory
                ?.collectAsState()
                ?.value
        val voiceMenuLabel =
            voiceStatusLabel?.let { stringResource(R.string.shell_root_voice_menu_item, it) }
        val overflowActions =
            buildList {
                if (host != null && voiceMenuLabel != null) {
                    add(
                        OverflowMenuAction(
                            label = voiceMenuLabel,
                            icon = voiceIcon,
                            onClick = { showVoiceControls = true },
                            testTag = "topbar_voice_status_menu_item",
                        ),
                    )
                }
                if (host != null) {
                    add(
                        OverflowMenuAction(
                            label = if (unreadCount > 0) "Notifications ($unreadCount)" else "Notifications",
                            icon = Icons.Filled.Notifications,
                            onClick = host::openNotificationDrawer,
                            testTag = "topbar_notifications_menu_item",
                        ),
                    )
                }
                add(
                    OverflowMenuAction(
                        label = "Theme & Layout",
                        icon = Icons.Filled.Palette,
                        onClick = onOpenAppearance,
                        testTag = "topbar_appearance_button",
                    ),
                )
                add(
                    OverflowMenuAction(
                        label = "Account Hub (${presenceStatus.label})",
                        icon = Icons.Filled.AccountCircle,
                        onClick = { showAccountHub = true },
                        testTag = "topbar_account_hub_button",
                    ),
                )
                if (host != null && teleportHistory != null && teleportHistory.canGoBack) {
                    add(
                        OverflowMenuAction(
                            label = "Teleport Back",
                            icon = Icons.AutoMirrored.Filled.ArrowBack,
                            onClick = { host.session.teleportBack() },
                            testTag = "topbar_overflow_tp_back",
                        ),
                    )
                }
                if (host != null && teleportHistory != null && teleportHistory.canGoForward) {
                    add(
                        OverflowMenuAction(
                            label = "Teleport Forward",
                            icon = Icons.AutoMirrored.Filled.ArrowForward,
                            onClick = { host.session.teleportForward() },
                            testTag = "topbar_overflow_tp_forward",
                        ),
                    )
                }
            }
        ThemedOverflowActionMenu(
            actions = overflowActions,
            contentDescription = "More actions",
            triggerTestTag = "topbar_more_actions_button",
        )
    } else {
        // Anchor 1b: Notification Center Bell with unread badge across all shells
        if (host != null) {
            NotificationBellButton(
                host = host,
                onClick = host::openNotificationDrawer,
            )
        }

        // Anchor 2: Theme & Layout selector
        ThemedIconButton(
            onClick = onOpenAppearance,
            modifier = Modifier.testTag("topbar_appearance_button").minimumInteractiveComponentSize(),
        ) {
            Icon(Icons.Filled.Palette, contentDescription = stringResource(R.string.shell_root_theme_and_layout))
        }

        // Anchor 3: Unified Account Hub (Avatar + Presence dot -> Profile, Presence, TP History, Alts, Log Out)
        ThemedIconButton(
            onClick = { showAccountHub = true },
            modifier =
            Modifier
                .testTag("topbar_account_hub_button")
                .minimumInteractiveComponentSize(),
        ) {
            Box(contentAlignment = Alignment.BottomEnd) {
                Icon(
                    imageVector = Icons.Filled.AccountCircle,
                    contentDescription = stringResource(R.string.shell_root_account_menu, presenceStatus.label),
                )
                val presenceDotShape = LocalLinkpointLook.current.badgeShape
                Box(
                    modifier =
                    Modifier
                        .size(9.dp)
                        .clip(presenceDotShape)
                        .background(presenceDotColor)
                        .border(1.5.dp, cs.surface, presenceDotShape),
                )
            }
        }
    }

    if (showAccountHub) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ThemedBottomSheet(
            onDismissRequest = { showAccountHub = false },
            sheetState = sheetState,
            paneTitleText = host?.activeAccountLabel() ?: "Resident",
            modifier = Modifier.testTag("account_hub_sheet"),
        ) {
            Column(
                modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Resident Header
                val residentName = host?.activeAccountLabel() ?: "Resident"
                val gridLabel =
                    if (host != null) {
                        val customGrids by host.customGrids.collectAsState()
                        Grid.byKey(host.prefs.gridKey, customGrids).label
                    } else {
                        "—"
                    }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(contentAlignment = Alignment.BottomEnd) {
                        Icon(
                            imageVector = Icons.Filled.AccountCircle,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(38.dp),
                        )
                        val sheetDotShape = LocalLinkpointLook.current.badgeShape
                        Box(
                            modifier =
                            Modifier
                                .size(11.dp)
                                .clip(sheetDotShape)
                                .background(presenceDotColor)
                                .border(1.5.dp, cs.surfaceContainerLow, sheetDotShape),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = residentName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.linkpointHeading(),
                        )
                        Text(
                            text = "$gridLabel · ${presenceStatus.label} · $balance",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    ThemedButton(
                        onClick = {
                            showAccountHub = false
                            onOpenMyProfile()
                        },
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("topbar_my_profile_button"),
                        variant = ThemedButtonVariant.TONAL,
                    ) {
                        Text(stringResource(R.string.shell_root_my_profile))
                    }
                }

                // Presence Quick-Switch Strip
                if (host != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        ThemedSectionTitle("Presence")
                        ThemedButton(
                            onClick = {
                                showAccountHub = false
                                showPresenceDialog = true
                            },
                            modifier = Modifier.testTag("account_hub_autoreply_button"),
                            variant = ThemedButtonVariant.TEXT,
                        ) {
                            Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.shell_root_auto_reply))
                        }
                    }
                    FlowRow(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PresenceStatus.entries.forEach { st ->
                            ThemedHudChip(
                                label = st.shortLabel,
                                icon = st.icon(),
                                selected = presenceStatus == st,
                                role = Role.RadioButton,
                                onClick = { host.setPresenceStatus(st) },
                                modifier = Modifier.testTag("account_hub_presence_${st.name.lowercase()}"),
                            )
                        }
                    }

                    // Teleport History (only shown when Back/Forward is available)
                    val teleportHistory by host.session.teleportHistory.collectAsState()
                    if (teleportHistory.canGoBack || teleportHistory.canGoForward) {
                        ThemedSectionTitle(stringResource(R.string.shell_root_teleport_history))
                        ThemedFlowActionRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalSpacing = 8.dp,
                            verticalSpacing = 8.dp,
                        ) {
                            ThemedButton(
                                onClick = {
                                    showAccountHub = false
                                    host.session.teleportBack()
                                },
                                enabled = teleportHistory.canGoBack,
                                modifier =
                                Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("topbar_teleport_back_button"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.shell_root_tp_back))
                            }
                            ThemedButton(
                                onClick = {
                                    showAccountHub = false
                                    host.session.teleportForward()
                                },
                                enabled = teleportHistory.canGoForward,
                                modifier =
                                Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("topbar_teleport_forward_button"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Text(stringResource(R.string.shell_root_tp_forward))
                                Spacer(Modifier.width(6.dp))
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowForward,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }

                    // Switch Alt & Quick Actions
                    val savedAccounts by host.savedAccounts.collectAsState()
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = cs.surfaceContainerHigh.copy(alpha = 0.65f),
                        border = BorderStroke(LocalLinkpointLayout.current.borderWidth, cs.outlineVariant.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            SafeListItem(
                                leadingContent = {
                                    Icon(
                                        Icons.Filled.SwitchAccount,
                                        contentDescription = null,
                                        tint = cs.primary,
                                    )
                                },
                                headlineContent = { Text(stringResource(R.string.shell_root_switch_alt_account)) },
                                supportingContent = {
                                    Text(
                                        if (savedAccounts.size > 1) {
                                            pluralStringResource(
                                                R.plurals.shell_root_saved_accounts_ready,
                                                savedAccounts.size,
                                                savedAccounts.size,
                                            )
                                        } else {
                                            stringResource(R.string.shell_root_manage_saved_accounts)
                                        },
                                    )
                                },
                                modifier =
                                Modifier
                                    .clickable(role = Role.Button) {
                                        showAccountHub = false
                                        showAltSwitcher = true
                                    }.testTag("topbar_alt_switcher_button"),
                            )
                        }
                    }
                }

                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

                // Separated safe Log Out footer (never accidentally tapped next to Theme)
                ThemedButton(
                    onClick = {
                        showAccountHub = false
                        showLogoutConfirm = true
                    },
                    border = BorderStroke(1.dp, cs.error.copy(alpha = 0.65f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error),
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("topbar_logout_button"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.shell_root_log_out))
                }
            }
        }
    }

    if (showLogoutConfirm) {
        ConfirmDestructiveDialog(
            title = stringResource(R.string.shell_root_confirm_logout_title),
            message = stringResource(R.string.shell_root_confirm_logout_message),
            confirmLabel = stringResource(R.string.shell_root_log_out),
            onConfirm = {
                showLogoutConfirm = false
                onLogout()
            },
            onDismiss = { showLogoutConfirm = false },
            confirmTestTag = "topbar_logout_confirm",
        )
    }

    if (host != null && showAltSwitcher) {
        AltAccountSwitcherDialog(
            host = host,
            onOpenPresenceSettings = { showPresenceDialog = true },
            onDismiss = { showAltSwitcher = false },
        )
    }
    if (host != null && showPresenceDialog) {
        PresenceSettingsDialog(
            host = host,
            onDismiss = { showPresenceDialog = false },
        )
    }
    if (host != null && showVoiceControls) {
        val voiceSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ThemedBottomSheet(
            onDismissRequest = { showVoiceControls = false },
            sheetState = voiceSheetState,
            modifier = Modifier.testTag("topbar_voice_controls_sheet"),
        ) {
            Box(
                modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 24.dp),
            ) {
                VoiceControlsSheet(
                    host = host,
                    onClose = { showVoiceControls = false },
                )
            }
        }
    }
}

/**
 * True whenever the on-screen soft keyboard (IME) is open or animating into view.
 * Mobile bottom-bar navigation shells hide their bottom dock while the IME is active so chat
 * composers and text fields sit flush above the keyboard without wasting vertical space.
 */
@Composable
internal fun rememberImeVisible(): Boolean {
    val density = LocalDensity.current
    return WindowInsets.ime.getBottom(density) > 0
}

/**
 * Applies a [Scaffold]'s inner padding, consumes those insets so system bars are never
 * double-counted, and applies [imePadding] so chat composers and text boxes ALWAYS remain
 * visibly above the on-screen soft keyboard in edge-to-edge mode.
 */
internal fun Modifier.keyboardSafeScaffoldBody(scaffoldPadding: PaddingValues): Modifier = this
    .padding(scaffoldPadding)
    .consumeWindowInsets(scaffoldPadding)
    .imePadding()
    .fillMaxSize()

@Composable
internal fun HeaderActionIcons(state: ShellChromeState) {
    HeaderActionIcons(
        balance = state.balance,
        onOpenBalance = state.onOpenBalance,
        onOpenMyProfile = state.onOpenMyProfile,
        onOpenAppearance = state.onOpenAppearance,
        onLogout = state.onLogout,
        host = state.host,
    )
}

@Composable
internal fun ShellScaffoldFrame(
    state: ShellChromeState,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.background,
    hideBottomBarOnWide: Boolean = true,
    topBar: @Composable () -> Unit = {},
    bottomBar: (@Composable () -> Unit)? = null,
    bodyWrapper: @Composable (PaddingValues, @Composable () -> Unit) -> Unit = { pad, body ->
        Box(Modifier.keyboardSafeScaffoldBody(pad)) { body() }
    },
    content: @Composable () -> Unit,
) {
    val imeVisible = rememberImeVisible()
    Scaffold(
        modifier = modifier,
        containerColor = containerColor,
        contentWindowInsets = safeAreaChromeInsets(),
        snackbarHost = { LinkpointSnackbarHost(state.snack) },
        topBar = topBar,
        bottomBar = {
            if (bottomBar != null && (!hideBottomBarOnWide || !state.isWide) && !imeVisible) {
                bottomBar()
            }
        },
    ) { pad ->
        bodyWrapper(pad, content)
    }
}

@Composable
internal fun ShellHeaderRow(
    state: ShellChromeState,
    modifier: Modifier = Modifier,
    titleText: String = state.title,
    subtitleText: String = state.subtitle,
    titleStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.titleMedium,
    titleColor: Color = Color.Unspecified,
    titleFontWeight: FontWeight? = null,
    titleLetterSpacing: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingActions: @Composable () -> Unit = { HeaderActionIcons(state) },
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leadingContent?.invoke()
        Column(Modifier.weight(1f)) {
            ShellTitleHeading(
                text = titleText,
                style = titleStyle,
                color = titleColor,
                fontWeight = titleFontWeight,
                letterSpacing = titleLetterSpacing,
            )
            if (subtitleText.isNotBlank()) {
                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.labelSmall,
                    color = subtitleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailingActions()
    }
}

/** Dispatches the active [NavChrome] to its corresponding Linkpoint layout shell. */
@Composable
internal fun LinkpointNavChromeShell(
    navChrome: NavChrome,
    state: ShellChromeState,
    content: @Composable () -> Unit,
) {
    when (navChrome) {
        NavChrome.LCARS_SPLIT_FRAME -> {
            LcarsSplitFrameShell(
                state = state,
                host = state.host,
                content = content,
            )
        }

        NavChrome.TOP_PIVOT -> {
            MetroPivotShell(state = state, content = content)
        }

        NavChrome.LEFT_RAIL -> {
            RuleAndRailShell(state = state, content = content)
        }

        NavChrome.BOTTOM_TERMINAL -> {
            TerminalWireframeShell(state = state, content = content)
        }

        NavChrome.BOTTOM_EDITORIAL -> {
            PressEditorialShell(state = state, content = content)
        }

        NavChrome.BOTTOM_DOCK -> {
            PolishedGlassShell(state = state, content = content)
        }

        NavChrome.ORBITAL_HUD -> {
            OrbitalHudShell(state = state, content = content)
        }

        NavChrome.COMPACT_DOCK -> {
            CompactDockShell(state = state, content = content)
        }

        NavChrome.PIP_BOY -> {
            PipBoyConsoleShell(state = state, content = content)
        }

        NavChrome.STARGATE_COMMAND -> {
            StargateCommandShell(state = state, content = content)
        }

        NavChrome.LIQUID_GLASS -> {
            LiquidGlassShell(state = state, content = content)
        }

        NavChrome.M3_EXPRESSIVE -> {
            M3ExpressiveShell(state = state, content = content)
        }

        NavChrome.WINAMP_CLASSIC -> {
            WinampClassicShell(state = state, content = content)
        }

        NavChrome.WIN95_CLASSIC -> {
            Win95ClassicShell(state = state, content = content)
        }

        NavChrome.FRUTIGER_AERO -> {
            FrutigerAeroShell(state = state, content = content)
        }

        NavChrome.PSP_XMB -> {
            PspXmbShell(state = state, content = content)
        }

        NavChrome.MAC_AQUA -> {
            MacAquaShell(state = state, content = content)
        }

        NavChrome.SWISS_GRID -> {
            SwissGridShell(state = state, content = content)
        }

        NavChrome.BRUTALIST -> {
            BrutalistShell(state = state, content = content)
        }

        NavChrome.SKEUOMORPH -> {
            SkeuomorphShell(state = state, content = content)
        }

        NavChrome.CYBERPUNK -> {
            CyberpunkShell(state = state, content = content)
        }
    }
}

/** 1. Polished / Glass: rounded floating pill dock on mobile, sleek side NavigationRail on wide screens. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PolishedGlassShell(
    state: ShellChromeState,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxSize().background(cs.background)) {
        if (state.isWide) {
            NavigationRail(
                containerColor = cs.surfaceContainer,
                contentColor = cs.onSurface,
                windowInsets = safeAreaChromeInsets().only(WindowInsetsSides.Start + WindowInsetsSides.Vertical),
                modifier = Modifier.testTag("shell_polished_rail"),
            ) {
                Column(
                    modifier =
                    Modifier
                        .verticalScroll(rememberScrollState())
                        .selectableGroup(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(8.dp))
                    for (dest in NavDestination.ALL_ITEMS) {
                        val active = state.isDestinationActive(dest)
                        val badgeCount = state.badgeCount(dest)
                        val interactionSource = remember { MutableInteractionSource() }
                        NavigationRailItem(
                            selected = active,
                            onClick = { state.onSelectDestination(dest) },
                            icon = {
                                ShellBadgedTabIcon(
                                    destination = dest,
                                    badgeCount = badgeCount,
                                    tint = if (active) cs.onSecondaryContainer else cs.onSurfaceVariant,
                                    active = active,
                                )
                            },
                            label = {
                                Text(
                                    localizedTabLabel(dest, useRailLabel = true),
                                    maxLines = 2,
                                    softWrap = true,
                                    textAlign = TextAlign.Center,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            interactionSource = interactionSource,
                            modifier = Modifier
                                .shellTabFocusRing(interactionSource, MaterialTheme.shapes.medium)
                                .testTag("nav_tab_${dest.testTagKey}"),
                        )
                    }
                }
            }
            VerticalDivider(color = cs.outlineVariant)
        }
        ShellScaffoldFrame(
            state = state,
            modifier = Modifier.weight(1f),
            containerColor = cs.background,
            topBar = {
                ShellTopBarFrame(
                    host = state.host,
                    modifier = Modifier.background(cs.surfaceContainer),
                ) {
                    TopAppBar(
                        windowInsets = WindowInsets(0, 0, 0, 0),
                        colors =
                        TopAppBarDefaults.topAppBarColors(
                            containerColor = cs.surfaceContainer,
                            titleContentColor = cs.onSurface,
                            actionIconContentColor = cs.onSurface,
                        ),
                        title = {
                            Column {
                                ShellTitleHeading(
                                    text = state.title,
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                if (state.subtitle.isNotBlank()) {
                                    Text(
                                        state.subtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        },
                        actions = { HeaderActionIcons(state) },
                    )
                }
            },
            bottomBar = {
                Box(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(cs.background)
                        .navigationBarsPadding()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Surface(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("shell_polished_dock"),
                        shape = MaterialTheme.shapes.large,
                        color = cs.surfaceContainerHigh,
                        contentColor = cs.onSurface,
                        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.7f)),
                        tonalElevation = 4.dp,
                    ) {
                        AdaptiveCompactNavBar(
                            items = NavDestination.COMPACT_ITEMS,
                            selectedItem = state.selectedDestination.compactSelection(),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically,
                        ) { dest, itemModifier, isScrollable ->
                            val active = state.selectedDestination.compactSelection() == dest
                            val badgeCount = state.badgeCount(dest)
                            val pillBg = if (active) cs.primaryContainer else Color.Transparent
                            val pillFg = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant
                            Column(
                                modifier =
                                itemModifier
                                    .minimumInteractiveComponentSize()
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 52.dp)
                                    .clip(MaterialTheme.shapes.medium)
                                    .background(pillBg)
                                    .shellTabSelectable(
                                        selected = active,
                                        shape = MaterialTheme.shapes.medium,
                                        onClick = { state.onSelectDestination(dest) },
                                    ).padding(vertical = 6.dp, horizontal = if (isScrollable) 10.dp else 2.dp)
                                    .testTag("nav_tab_${dest.testTagKey}"),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                ShellBadgedTabIcon(
                                    destination = dest,
                                    badgeCount = badgeCount,
                                    tint = pillFg,
                                    iconSize = 20.dp,
                                    active = active,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    localizedTabLabel(dest),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = pillFg,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = if (isScrollable) TextOverflow.Clip else TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            },
            content = content,
        )
    }
}

/** 2. Terminal: crisp 1dp wireframe chrome, monospace status readout, `>` active command tabs. */
@Composable
private fun TerminalWireframeShell(
    state: ShellChromeState,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxSize().background(cs.background)) {
        if (state.isWide) {
            ScrollableShellRail(
                baseWidth = 124.dp,
                modifier =
                Modifier
                    .fillMaxHeight()
                    .background(cs.surface)
                    .testTag("shell_terminal_rail"),
                contentPadding = PaddingValues(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    stringResource(R.string.shell_root_nav),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.primary,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                )
                for (dest in NavDestination.ALL_ITEMS) {
                    val active = state.isDestinationActive(dest)
                    val badgeCount = state.badgeCount(dest)
                    val tabFg = if (active) cs.onPrimaryContainer else cs.onSurface
                    Row(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .border(1.dp, if (active) cs.primary else cs.outlineVariant, MaterialTheme.shapes.small)
                            .background(if (active) cs.primaryContainer else cs.surface, MaterialTheme.shapes.small)
                            .shellTabSelectable(
                                selected = active,
                                shape = MaterialTheme.shapes.small,
                                onClick = { state.onSelectDestination(dest) },
                            ).padding(horizontal = 8.dp, vertical = 8.dp)
                            .testTag("nav_tab_${dest.testTagKey}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = if (active) "> " else "  ",
                            style = MaterialTheme.typography.labelMedium,
                            color = tabFg,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                        Text(
                            text = localizedTabLabel(dest, ShellTabLabelCasing.UPPERCASE, useRailLabel = true),
                            style = MaterialTheme.typography.labelMedium,
                            color = tabFg,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        ShellTabBadge(count = badgeCount, destination = dest, active = active)
                    }
                }
            }
            VerticalDivider(thickness = 1.dp, color = cs.primary.copy(alpha = 0.5f))
        }

        ShellScaffoldFrame(
            state = state,
            modifier = Modifier.weight(1f),
            containerColor = cs.background,
            topBar = {
                ShellTopBarFrame(
                    host = state.host,
                    modifier = Modifier.background(cs.surface),
                ) {
                    ShellHeaderRow(
                        state = state,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        titleText = "[ ${state.title} ]",
                        subtitleText =
                        if (state.subtitle.isNotBlank()) {
                            stringResource(R.string.shell_root_uid, state.subtitle.uppercase())
                        } else {
                            ""
                        },
                        titleStyle = MaterialTheme.typography.titleSmall,
                        titleColor = cs.primary,
                    )
                    HorizontalDivider(thickness = 1.dp, color = cs.primary.copy(alpha = 0.65f))
                }
            },
            bottomBar = {
                Column(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(cs.surface)
                        .navigationBarsPadding()
                        .testTag("shell_terminal_bar"),
                ) {
                    HorizontalDivider(thickness = 1.dp, color = cs.primary.copy(alpha = 0.65f))
                    AdaptiveCompactNavBar(
                        items = NavDestination.COMPACT_ITEMS,
                        selectedItem = state.selectedDestination.compactSelection(),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        scrollHorizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) { dest, itemModifier, isScrollable ->
                        val active = state.selectedDestination.compactSelection() == dest
                        val badgeCount = state.badgeCount(dest)
                        val tabFg = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant
                        Column(
                            modifier =
                            itemModifier
                                .minimumInteractiveComponentSize()
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .border(
                                    1.dp,
                                    if (active) cs.primary else cs.outlineVariant,
                                    MaterialTheme.shapes.small,
                                ).background(
                                    if (active) cs.primaryContainer else Color.Transparent,
                                    MaterialTheme.shapes.small,
                                ).shellTabSelectable(
                                    selected = active,
                                    shape = MaterialTheme.shapes.small,
                                    onClick = { state.onSelectDestination(dest) },
                                ).padding(vertical = 5.dp, horizontal = if (isScrollable) 10.dp else 2.dp)
                                .testTag("nav_tab_${dest.testTagKey}"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            ShellBadgedTabIcon(
                                destination = dest,
                                badgeCount = badgeCount,
                                tint = tabFg,
                                iconSize = 16.dp,
                                active = active,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (active) {
                                    Text(
                                        text = ">",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = tabFg,
                                        modifier = Modifier.clearAndSetSemantics {},
                                    )
                                }
                                Text(
                                    text = localizedTabLabel(dest, ShellTabLabelCasing.UPPERCASE),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tabFg,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = if (isScrollable) TextOverflow.Clip else TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            },
            content = content,
        )
    }
}

/**
 * 3. LCARS: authentic split-frame elbow geometry on a pure-black void
 * (docs/NEW-VERSION-DESIGN.md §7 — never recoloured cards).
 */
@Composable
private fun LcarsSplitFrameShell(
    state: ShellChromeState,
    host: ViewerHost,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val layout = LocalLinkpointLayout.current
    val look = LocalLinkpointLook.current
    val imeVisible = rememberImeVisible()
    val spineWidth = rememberAdaptiveRailWidth(114.dp)
    val blockColors = listOf(cs.primary, cs.secondary, cs.tertiary, cs.primaryContainer, cs.secondary, cs.tertiary)
    val blockOnColors =
        listOf(cs.onPrimary, cs.onSecondary, cs.onTertiary, cs.onPrimaryContainer, cs.onSecondary, cs.onTertiary)
    val lcarsCodes =
        listOf(
            "01-CHT",
            "02-FRN",
            "03-RDR",
            "04-MAP",
            "05-WRL",
            "06-INV",
            "07-OTF",
            "08-OBJ",
            "09-PRC",
            "10-L$",
            "11-MUT",
            "12-SYS",
        )

    Scaffold(
        containerColor = cs.background,
        snackbarHost = { LinkpointSnackbarHost(state.snack) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { pad ->
        val lcarsInsets = safeAreaChromeInsets().union(WindowInsets.ime)
        Column(
            modifier =
            Modifier
                .padding(pad)
                .consumeWindowInsets(pad)
                .fillMaxSize()
                .background(cs.background)
                .windowInsetsPadding(lcarsInsets)
                .consumeWindowInsets(lcarsInsets)
                .testTag("shell_lcars_frame"),
        ) {
            ShellTopBarFrame(
                host = state.host,
                applyStatusBarsPadding = false,
            ) {
                if (state.isWide) {
                    // Top LCARS authentic swept concave-inner-radius elbow bar
                    Row(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 58.dp)
                            .height(IntrinsicSize.Min)
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        // Swept LCARS elbow (outer top-left arc + inner concave quarter-arc cut)
                        Box(
                            modifier =
                            Modifier
                                .width(spineWidth + 20.dp)
                                .fillMaxHeight(),
                        ) {
                            Canvas(Modifier.fillMaxSize()) {
                                val spineW = spineWidth.toPx()
                                val barH = 16.dp.toPx()
                                val outerR = 26.dp.toPx().coerceAtMost(size.height * 0.7f)
                                val innerR = 16.dp.toPx().coerceAtMost(size.height - barH)
                                val elbowPath =
                                    Path().apply {
                                        moveTo(0f, size.height)
                                        lineTo(0f, outerR)
                                        arcTo(
                                            rect = Rect(0f, 0f, outerR * 2f, outerR * 2f),
                                            startAngleDegrees = 180f,
                                            sweepAngleDegrees = 90f,
                                            forceMoveTo = false,
                                        )
                                        lineTo(size.width, 0f)
                                        lineTo(size.width, barH)
                                        lineTo(spineW + innerR, barH)
                                        arcTo(
                                            rect = Rect(spineW, barH, spineW + innerR * 2f, barH + innerR * 2f),
                                            startAngleDegrees = 270f,
                                            sweepAngleDegrees = -90f,
                                            forceMoveTo = false,
                                        )
                                        lineTo(spineW, size.height)
                                        close()
                                    }
                                drawPath(elbowPath, color = cs.primary)
                            }
                            Text(
                                text = stringResource(R.string.shell_root_lcars_47),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Black,
                                letterSpacing = 0.8.sp,
                                color = cs.onPrimary,
                                maxLines = 1,
                                modifier =
                                Modifier
                                    .align(Alignment.BottomStart)
                                    .width(spineWidth)
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                            )
                        }
                        Spacer(Modifier.width(3.dp))
                        // Horizontal sweep bar + live title
                        Column(
                            modifier =
                            Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .height(16.dp),
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Box(
                                    Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .background(cs.primary),
                                )
                                Box(
                                    Modifier
                                        .width(44.dp)
                                        .fillMaxHeight()
                                        .background(cs.secondary),
                                )
                                Box(
                                    Modifier
                                        .width(24.dp)
                                        .fillMaxHeight()
                                        .clip(look.navIndicatorShape)
                                        .background(cs.tertiary),
                                )
                            }
                            ShellHeaderRow(
                                state = state,
                                modifier = Modifier.padding(start = 4.dp),
                                titleText = state.title.uppercase(),
                                subtitleText = state.subtitle.uppercase(),
                                titleStyle = MaterialTheme.typography.titleSmall,
                                titleColor = cs.primary,
                                titleFontWeight = FontWeight.Black,
                                titleLetterSpacing = 1.2.sp,
                                subtitleColor = cs.secondary,
                            )
                        }
                    }
                } else {
                    // Compact LCARS swept top strip + full-width header (no side rail on phones)
                    Column(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier =
                                Modifier
                                    .clip(RoundedCornerShape(topStart = layout.cornerMedium, bottomStart = layout.cornerMedium))
                                    .background(cs.primary)
                                    .padding(horizontal = 10.dp, vertical = 3.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = stringResource(R.string.shell_root_lcars_47),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Black,
                                    letterSpacing = 0.8.sp,
                                    color = cs.onPrimary,
                                    maxLines = 1,
                                )
                            }
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(20.dp)
                                    .background(cs.primary),
                            )
                            Box(
                                Modifier
                                    .width(44.dp)
                                    .height(20.dp)
                                    .background(cs.secondary),
                            )
                            Box(
                                Modifier
                                    .width(26.dp)
                                    .height(20.dp)
                                    .clip(look.navIndicatorShape)
                                    .background(cs.tertiary),
                            )
                        }
                        ShellHeaderRow(
                            state = state,
                            modifier = Modifier.padding(horizontal = 4.dp),
                            titleText = state.title.uppercase(),
                            subtitleText = state.subtitle.uppercase(),
                            titleStyle = MaterialTheme.typography.titleSmall,
                            titleColor = cs.primary,
                            titleFontWeight = FontWeight.Black,
                            titleLetterSpacing = 1.2.sp,
                            subtitleColor = cs.secondary,
                        )
                    }
                }
            }

            Spacer(Modifier.height(3.dp))

            // Split-frame body on wide screens; full-width viewport on compact phones
            Row(
                modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 4.dp, bottom = if (state.isWide) 4.dp else 2.dp),
            ) {
                if (state.isWide) {
                    ScrollableShellRail(
                        modifier =
                        Modifier
                            .width(spineWidth)
                            .fillMaxHeight()
                            .testTag("shell_lcars_rail"),
                        applySystemBarPadding = false,
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        val subViewSelections by host.subViews.activeSubViews.collectAsState()
                        val activeMoreSubscreen by host.activeMoreSubscreen.collectAsState()
                        val activeWorldToolName by host.activeWorldToolName.collectAsState()
                        val activePeopleHubTab by host.activePeopleHubTab.collectAsState()
                        NavDestination.ALL_ITEMS.forEachIndexed { idx, dest ->
                            val isPrimaryActive = state.selectedDestination == dest
                            val active = state.isDestinationActive(dest)
                            val badgeCount = state.badgeCount(dest)
                            val bg = if (active) cs.onBackground else blockColors[idx % blockColors.size]
                            val fg = if (active) cs.background else blockOnColors[idx % blockOnColors.size]
                            val code = lcarsCodes.getOrElse(idx) { "${(idx + 1).toString().padStart(2, '0')}-LP" }
                            val shape =
                                if (idx == NavDestination.ALL_ITEMS.lastIndex) {
                                    RoundedCornerShape(
                                        bottomStart = layout.cornerMedium,
                                        topEnd = layout.cornerMedium,
                                        bottomEnd = layout.cornerMedium,
                                    )
                                } else {
                                    look.navIndicatorShape
                                }
                            Column(
                                modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 52.dp)
                                    .clip(shape)
                                    .background(bg)
                                    .shellTabSelectable(
                                        selected = active,
                                        shape = shape,
                                        onClick = { state.onSelectDestination(dest) },
                                    ).padding(horizontal = 6.dp, vertical = 5.dp)
                                    .testTag("nav_tab_${dest.testTagKey}"),
                                horizontalAlignment = Alignment.End,
                                verticalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    ShellTabBadge(
                                        count = badgeCount,
                                        destination = dest,
                                        active = active,
                                    )
                                    Text(
                                        text = code,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = fg.copy(alpha = 0.8f),
                                        maxLines = 1,
                                    )
                                    Icon(dest.icon, contentDescription = null, tint = fg, modifier = Modifier.size(15.dp))
                                }
                                Text(
                                    text = localizedTabLabel(dest, ShellTabLabelCasing.UPPERCASE, useRailLabel = true),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Black,
                                    letterSpacing = 0.8.sp,
                                    color = fg,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (isPrimaryActive) {
                                val subViewKey = resolveSubViewKey(
                                    destination = dest,
                                    activeMoreSubscreen = activeMoreSubscreen,
                                    activeWorldToolName = activeWorldToolName,
                                    activePeopleHubTab = activePeopleHubTab,
                                )
                                val subEntries = if (subViewKey != null && ScreenSubViewRegistry.hasLiveShellConsumer(subViewKey)) {
                                    host.subViews.entriesFor(subViewKey)
                                } else {
                                    emptyList()
                                }
                                if (subViewKey != null && subEntries.isNotEmpty()) {
                                    val selectedSubId = subViewSelections[subViewKey] ?: subEntries.first().id
                                    val activeSubBg = cs.primaryContainer
                                    val activeSubFg =
                                        ColorContrast.bestOnColor(
                                            container = activeSubBg,
                                            preferred = cs.onPrimaryContainer,
                                            alternate = cs.scrim,
                                            minRatio = ColorContrast.WCAG_AA_TEXT,
                                        )
                                    val performSubViewAudio = rememberUiAudioPerformer()
                                    val subShape = look.navIndicatorShape
                                    Column(
                                        modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(start = 10.dp)
                                            .selectableGroup()
                                            .testTag("lcars_subview_group_${subViewKey.lowercase()}"),
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        subEntries.forEach { entry ->
                                            val isSubActive = entry.id == selectedSubId
                                            val segBg = if (isSubActive) activeSubBg else cs.surfaceContainerHigh
                                            val segFg = if (isSubActive) activeSubFg else cs.onSurfaceVariant
                                            Row(
                                                modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                    .clip(subShape)
                                                    .background(segBg)
                                                    .shellTabSelectable(
                                                        selected = isSubActive,
                                                        shape = subShape,
                                                        onClick = {
                                                            if (!isSubActive) {
                                                                performSubViewAudio(UiInteractionSound.TAB_SWITCH)
                                                            }
                                                            host.subViews.select(subViewKey, entry.id)
                                                        },
                                                    ).padding(horizontal = 6.dp, vertical = 4.dp)
                                                    .testTag("lcars_subview_${subViewKey.lowercase()}_${entry.id}"),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    text = entry.shortLabel.uppercase(),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Black,
                                                    color = segFg,
                                                    maxLines = 2,
                                                    softWrap = true,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false),
                                                )
                                                if (entry.code.isNotBlank()) {
                                                    Text(
                                                        text = entry.code,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.Bold,
                                                        color = segFg.copy(alpha = 0.75f),
                                                        maxLines = 1,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        // Decorative LCARS lower spine fill block anchoring the vertical column
                        Box(
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 22.dp)
                                .clip(
                                    RoundedCornerShape(
                                        bottomStart = layout.cornerMedium,
                                        topEnd = layout.cornerMedium / 3,
                                        bottomEnd = layout.cornerMedium / 3,
                                    ),
                                ).background(cs.tertiary.copy(alpha = 0.72f))
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                            contentAlignment = Alignment.BottomEnd,
                        ) {
                            Text(
                                text = stringResource(R.string.shell_root_47_ok),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Black,
                                color = cs.onTertiary,
                            )
                        }
                    }

                    Spacer(Modifier.width(6.dp))
                }

                // Main content viewport nestled inside the LCARS elbow (or full-width on compact)
                Surface(
                    modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    shape =
                    if (state.isWide) {
                        look.panelShape
                    } else {
                        RoundedCornerShape(layout.cornerMedium)
                    },
                    color = cs.surface,
                    contentColor = cs.onSurface,
                ) {
                    content()
                }
            }

            if (!state.isWide && !imeVisible) {
                Surface(
                    color = cs.surface,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("shell_lcars_bar"),
                ) {
                    AdaptiveCompactNavBar(
                        items = NavDestination.COMPACT_ITEMS,
                        selectedItem = state.selectedDestination.compactSelection(),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        scrollHorizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) { dest, itemModifier, isScrollable ->
                        val active = state.selectedDestination.compactSelection() == dest
                        val badgeCount = state.badgeCount(dest)
                        val pillBg = if (active) cs.primaryContainer else Color.Transparent
                        val pillFg = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant
                        Column(
                            modifier =
                            itemModifier
                                .minimumInteractiveComponentSize()
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(look.buttonShape)
                                .background(pillBg)
                                .shellTabSelectable(
                                    selected = active,
                                    shape = look.buttonShape,
                                    onClick = { state.onSelectDestination(dest) },
                                ).padding(vertical = 5.dp, horizontal = if (isScrollable) 12.dp else 4.dp)
                                .testTag("nav_tab_${dest.testTagKey}"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            ShellBadgedTabIcon(
                                destination = dest,
                                badgeCount = badgeCount,
                                tint = pillFg,
                                iconSize = 18.dp,
                                active = active,
                            )
                            Text(
                                text = localizedTabLabel(dest, ShellTabLabelCasing.UPPERCASE),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = pillFg,
                                maxLines = 1,
                                softWrap = false,
                                overflow = if (isScrollable) TextOverflow.Clip else TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 4. Metro / Zune HD: authentic Windows Phone 7 & Zune HD typographic panorama shell —
 * uppercase crisp app eyebrow, massive Light-weight lowercase pivot headers with off-edge
 * muted peek, 0dp flat chrome, and subtle WP7 bottom application bar ellipsis cue.
 */
@Composable
private fun MetroPivotShell(
    state: ShellChromeState,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    Row(Modifier.fillMaxSize().background(cs.background)) {
        if (state.isWide) {
            ScrollableShellRail(
                baseWidth = 136.dp,
                modifier =
                Modifier
                    .fillMaxHeight()
                    .background(cs.background)
                    .testTag("shell_metro_rail"),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                for (dest in NavDestination.ALL_ITEMS) {
                    val active = state.isDestinationActive(dest)
                    val badgeCount = state.badgeCount(dest)
                    Row(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .shellTabSelectable(
                                selected = active,
                                shape = RectangleShape,
                                onClick = { state.onSelectDestination(dest) },
                            ).padding(vertical = 6.dp, horizontal = 4.dp)
                            .testTag("nav_tab_${dest.testTagKey}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier =
                            Modifier
                                .width(3.dp)
                                .height(24.dp)
                                .background(if (active) cs.primary else Color.Transparent),
                        )
                        Text(
                            text = localizedTabLabel(dest, ShellTabLabelCasing.LOWERCASE, useRailLabel = true),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = if (active) FontWeight.Normal else FontWeight.Light,
                            color = if (active) cs.onBackground else lp.mutedTabOnBackground,
                            maxLines = 2,
                            softWrap = true,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        ShellTabBadge(count = badgeCount, destination = dest, active = active)
                    }
                }
            }
            VerticalDivider(thickness = 1.dp, color = cs.outlineVariant.copy(alpha = 0.4f))
        }

        ShellScaffoldFrame(
            state = state,
            modifier = Modifier.weight(1f),
            containerColor = cs.background,
            hideBottomBarOnWide = true,
            topBar = {
                ShellTopBarFrame(
                    host = state.host,
                    modifier =
                    Modifier
                        .background(cs.background)
                        .testTag("shell_metro_pivot"),
                ) {
                    // Crisp WP7/Zune uppercase app eyebrow row
                    ShellHeaderRow(
                        state = state,
                        modifier = Modifier.padding(start = 16.dp, end = 6.dp, top = 6.dp),
                        titleText = stringResource(R.string.shell_root_linkpoint, state.title.uppercase()),
                        subtitleText = state.subtitle.lowercase(),
                        titleStyle = MaterialTheme.typography.labelMedium,
                        titleColor = cs.primary,
                        titleFontWeight = FontWeight.Bold,
                        titleLetterSpacing = 1.4.sp,
                    )
                    if (!state.isWide) {
                        // Oversized Zune/WP7 horizontal panorama pivot strip (5 canonical compactPivotSections, 0dp accent rule)
                        AdaptiveCompactNavBar(
                            items = NavDestination.COMPACT_PIVOT_ITEMS,
                            selectedItem = state.selectedDestination.takeIf { it in NavDestination.COMPACT_PIVOT_ITEMS },
                            forceScroll = true,
                            contentPadding = PaddingValues(start = 16.dp, end = 24.dp, top = 0.dp, bottom = 4.dp),
                            scrollHorizontalArrangement = Arrangement.spacedBy(20.dp),
                            verticalAlignment = Alignment.Bottom,
                        ) { dest, itemModifier, _ ->
                            val active = state.isDestinationActive(dest)
                            val badgeCount = state.badgeCount(dest)
                            Column(
                                modifier =
                                itemModifier
                                    .minimumInteractiveComponentSize()
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .shellTabSelectable(
                                        selected = active,
                                        shape = RectangleShape,
                                        onClick = { state.onSelectDestination(dest) },
                                    ).padding(top = 2.dp, bottom = 4.dp)
                                    .testTag("nav_tab_${dest.testTagKey}"),
                                verticalArrangement = Arrangement.Bottom,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = localizedTabLabel(dest, ShellTabLabelCasing.LOWERCASE),
                                        style = MaterialTheme.typography.headlineMedium,
                                        fontSize = 30.sp,
                                        lineHeight = 34.sp,
                                        fontWeight = FontWeight.Light,
                                        letterSpacing = (-0.5).sp,
                                        color = if (active) cs.onBackground else lp.mutedTabOnBackground,
                                        maxLines = 1,
                                    )
                                    LinkpointBadge(
                                        count = badgeCount,
                                        tag = "nav_badge_${dest.testTagKey}",
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                }
                                Spacer(Modifier.height(3.dp))
                                Box(
                                    modifier =
                                    Modifier
                                        .width(if (active) 44.dp else 0.dp)
                                        .height(3.dp)
                                        .background(if (active) cs.primary else Color.Transparent),
                                )
                            }
                        }
                    }
                }
            },
            bottomBar = {
                // Authentic WP7 minimalist application bar strip with interactive ellipsis menu for secondary destinations
                val secondaryDestinations = NavDestination.ALL_ITEMS.filterNot { it in NavDestination.COMPACT_PIVOT_ITEMS }
                val secondaryActions =
                    secondaryDestinations.map { dest ->
                        OverflowMenuAction(
                            label = localizedTabLabel(dest, ShellTabLabelCasing.LOWERCASE),
                            icon = dest.icon,
                            onClick = { state.onSelectDestination(dest) },
                            testTag = "metro_appbar_dest_${dest.testTagKey}",
                        )
                    }
                Row(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(cs.surfaceContainerLow)
                        .navigationBarsPadding()
                        .padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp)
                        .testTag("shell_metro_appbar"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "${localizedTabLabel(
                            state.selectedDestination,
                            ShellTabLabelCasing.LOWERCASE,
                        )}  ·  ${state.balance}",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                    )
                    ThemedOverflowActionMenu(
                        actions = secondaryActions,
                        contentDescription = stringResource(R.string.tab_more),
                        triggerTestTag = "metro_appbar_more_button",
                    )
                }
            },
            content = content,
        )
    }
}

/** 5. Art Deco: architectural left rail on wide screens and double-ruled bottom bar on phones. */
@Composable
private fun RuleAndRailShell(
    state: ShellChromeState,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme

    Row(
        modifier =
        Modifier
            .fillMaxSize()
            .background(cs.background)
            .testTag("shell_rule_rail"),
    ) {
        if (state.isWide) {
            ScrollableShellRail(
                baseWidth = 92.dp,
                modifier =
                Modifier
                    .fillMaxHeight()
                    .background(cs.surfaceContainerLow)
                    .testTag("shell_rule_rail_rail"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(10.dp))
                Box(
                    modifier =
                    Modifier
                        .width(24.dp)
                        .height(2.dp)
                        .background(cs.primary),
                )
                Spacer(Modifier.height(10.dp))
                for (dest in NavDestination.ALL_ITEMS) {
                    val active = state.isDestinationActive(dest)
                    val badgeCount = state.badgeCount(dest)
                    Row(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 56.dp)
                            .background(if (active) cs.surfaceContainerHigh else Color.Transparent)
                            .shellTabSelectable(
                                selected = active,
                                shape = RectangleShape,
                                onClick = { state.onSelectDestination(dest) },
                            ).testTag("nav_tab_${dest.testTagKey}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier =
                            Modifier
                                .width(3.dp)
                                .height(32.dp)
                                .background(if (active) cs.primary else Color.Transparent),
                        )
                        Column(
                            modifier =
                            Modifier
                                .weight(1f)
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            ShellBadgedTabIcon(
                                destination = dest,
                                badgeCount = badgeCount,
                                tint = if (active) cs.primary else cs.onSurfaceVariant,
                                iconSize = 20.dp,
                                active = active,
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = localizedTabLabel(dest, ShellTabLabelCasing.UPPERCASE, useRailLabel = true),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (active) cs.onSurface else cs.onSurfaceVariant,
                                maxLines = 2,
                                softWrap = true,
                                textAlign = TextAlign.Center,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = cs.outlineVariant.copy(alpha = 0.5f))
                }
            }

            VerticalDivider(thickness = 1.dp, color = cs.outlineVariant)
        }

        ShellScaffoldFrame(
            state = state,
            modifier = Modifier.weight(1f),
            containerColor = cs.background,
            topBar = {
                ShellTopBarFrame(
                    host = state.host,
                    modifier = Modifier.background(cs.surface),
                ) {
                    ShellHeaderRow(
                        state = state,
                        modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        subtitleText = state.subtitle.uppercase(),
                        titleStyle = MaterialTheme.typography.titleSmall,
                    )
                    // Signature double hairline architectural rule
                    HorizontalDivider(thickness = 1.dp, color = cs.primary)
                    Spacer(Modifier.height(2.dp))
                    HorizontalDivider(thickness = 0.5.dp, color = cs.outlineVariant)
                }
            },
            bottomBar = {
                Column(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(cs.surfaceContainerLow)
                        .navigationBarsPadding()
                        .testTag("shell_rule_rail_bar"),
                ) {
                    HorizontalDivider(thickness = 1.dp, color = cs.primary)
                    Spacer(Modifier.height(2.dp))
                    HorizontalDivider(thickness = 0.5.dp, color = cs.outlineVariant)
                    AdaptiveCompactNavBar(
                        items = NavDestination.COMPACT_ITEMS,
                        selectedItem = state.selectedDestination.compactSelection(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        scrollHorizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) { dest, itemModifier, isScrollable ->
                        val active = state.selectedDestination.compactSelection() == dest
                        val badgeCount = state.badgeCount(dest)
                        Column(
                            modifier =
                            itemModifier
                                .minimumInteractiveComponentSize()
                                .defaultMinSize(minWidth = 48.dp, minHeight = 52.dp)
                                .background(if (active) cs.surfaceContainerHigh else Color.Transparent)
                                .shellTabSelectable(
                                    selected = active,
                                    shape = RectangleShape,
                                    onClick = { state.onSelectDestination(dest) },
                                ).testTag("nav_tab_${dest.testTagKey}"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier =
                                (if (isScrollable) Modifier.width(32.dp) else Modifier.fillMaxWidth(0.7f))
                                    .height(3.dp)
                                    .background(if (active) cs.primary else Color.Transparent),
                            )
                            Column(
                                modifier = Modifier.padding(
                                    vertical = 5.dp,
                                    horizontal = if (isScrollable) 10.dp else 2.dp,
                                ),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                ShellBadgedTabIcon(
                                    destination = dest,
                                    badgeCount = badgeCount,
                                    tint = if (active) cs.primary else cs.onSurfaceVariant,
                                    iconSize = 18.dp,
                                    active = active,
                                )
                                Text(
                                    text = localizedTabLabel(dest, ShellTabLabelCasing.UPPERCASE),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) cs.onSurface else cs.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = if (isScrollable) TextOverflow.Clip else TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            },
            content = content,
        )
    }
}

/** 6. Press: editorial serif masthead framed by ink rules + clean ruled index strip. */
@Composable
private fun PressEditorialShell(
    state: ShellChromeState,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxSize().background(cs.background)) {
        if (state.isWide) {
            ScrollableShellRail(
                baseWidth = 116.dp,
                modifier =
                Modifier
                    .fillMaxHeight()
                    .background(cs.background)
                    .testTag("shell_press_rail"),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    stringResource(R.string.shell_root_contents),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
                HorizontalDivider(
                    thickness = 1.5.dp,
                    color = cs.onBackground,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
                for (dest in NavDestination.ALL_ITEMS) {
                    val active = state.isDestinationActive(dest)
                    val badgeCount = state.badgeCount(dest)
                    Row(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .shellTabSelectable(
                                selected = active,
                                shape = RectangleShape,
                                onClick = { state.onSelectDestination(dest) },
                            ).padding(vertical = 8.dp, horizontal = 4.dp)
                            .testTag("nav_tab_${dest.testTagKey}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = localizedTabLabel(dest, useRailLabel = true),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                            color = if (active) cs.primary else cs.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        ShellTabBadge(count = badgeCount, destination = dest, active = active)
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = cs.outlineVariant)
                }
            }
            VerticalDivider(thickness = 1.dp, color = cs.outlineVariant)
        }

        ShellScaffoldFrame(
            state = state,
            modifier = Modifier.weight(1f),
            containerColor = cs.background,
            topBar = {
                ShellTopBarFrame(
                    host = state.host,
                    modifier = Modifier.background(cs.background),
                ) {
                    ShellHeaderRow(
                        state = state,
                        modifier = Modifier.padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 6.dp),
                        titleStyle = MaterialTheme.typography.titleLarge,
                    )
                    HorizontalDivider(
                        thickness = 1.5.dp,
                        color = cs.onBackground.copy(alpha = 0.75f),
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                    Spacer(Modifier.height(2.dp))
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = cs.outlineVariant,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
            },
            bottomBar = {
                Column(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(cs.surface)
                        .navigationBarsPadding()
                        .testTag("shell_press_bar"),
                ) {
                    HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
                    AdaptiveCompactNavBar(
                        items = NavDestination.COMPACT_ITEMS,
                        selectedItem = state.selectedDestination.compactSelection(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        scrollHorizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) { dest, itemModifier, isScrollable ->
                        val active = state.selectedDestination.compactSelection() == dest
                        val badgeCount = state.badgeCount(dest)
                        Column(
                            modifier =
                            itemModifier
                                .minimumInteractiveComponentSize()
                                .defaultMinSize(minWidth = 48.dp, minHeight = 52.dp)
                                .shellTabSelectable(
                                    selected = active,
                                    shape = RectangleShape,
                                    onClick = { state.onSelectDestination(dest) },
                                ).padding(horizontal = if (isScrollable) 10.dp else 0.dp)
                                .testTag("nav_tab_${dest.testTagKey}"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier =
                                (if (isScrollable) Modifier.width(32.dp) else Modifier.fillMaxWidth(0.7f))
                                    .height(2.5.dp)
                                    .background(if (active) cs.primary else Color.Transparent),
                            )
                            Spacer(Modifier.height(6.dp))
                            ShellBadgedTabIcon(
                                destination = dest,
                                badgeCount = badgeCount,
                                tint = if (active) cs.onSurface else cs.onSurfaceVariant,
                                iconSize = 18.dp,
                                active = active,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = localizedTabLabel(dest),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                color = if (active) cs.onSurface else cs.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                                overflow = if (isScrollable) TextOverflow.Clip else TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(6.dp))
                        }
                    }
                }
            },
            content = content,
        )
    }
}

/** 7. Orbital HUD: floating translucent spatial canopy + glowing capsule pill dock. */
@Composable
private fun OrbitalHudShell(
    state: ShellChromeState,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val capsuleShape = look.navIndicatorShape
    Row(Modifier.fillMaxSize().background(cs.background)) {
        if (state.isWide) {
            ScrollableShellRail(
                baseWidth = 88.dp,
                modifier =
                Modifier
                    .fillMaxHeight()
                    .background(cs.surfaceContainer)
                    .testTag("shell_orbital_rail"),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .size(10.dp)
                        .clip(look.badgeShape)
                        .background(cs.primary),
                )
                for (dest in NavDestination.ALL_ITEMS) {
                    val active = state.isDestinationActive(dest)
                    val badgeCount = state.badgeCount(dest)
                    Column(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 52.dp)
                            .clip(capsuleShape)
                            .border(
                                width = if (active) 1.5.dp else 1.dp,
                                color = if (active) cs.primary else cs.outlineVariant,
                                shape = capsuleShape,
                            ).background(
                                if (active) cs.primaryContainer else cs.surfaceContainerHigh.copy(alpha = 0.6f),
                            ).shellTabSelectable(
                                selected = active,
                                shape = capsuleShape,
                                onClick = { state.onSelectDestination(dest) },
                            ).padding(vertical = 8.dp, horizontal = 4.dp)
                            .testTag("nav_tab_${dest.testTagKey}"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        ShellBadgedTabIcon(
                            destination = dest,
                            badgeCount = badgeCount,
                            tint = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                            iconSize = 18.dp,
                            active = active,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = localizedTabLabel(dest, ShellTabLabelCasing.UPPERCASE, useRailLabel = true),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                            maxLines = 2,
                            softWrap = true,
                            textAlign = TextAlign.Center,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            VerticalDivider(color = cs.primary.copy(alpha = 0.25f))
        }

        ShellScaffoldFrame(
            state = state,
            modifier = Modifier.weight(1f),
            containerColor = cs.background,
            topBar = {
                ShellTopBarFrame(
                    host = state.host,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = capsuleShape,
                        color = cs.surfaceContainerHigh.copy(alpha = 0.90f),
                        border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.4f)),
                        tonalElevation = 4.dp,
                    ) {
                        ShellHeaderRow(
                            state = state,
                            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                            subtitleText = state.subtitle.uppercase(),
                            titleStyle = MaterialTheme.typography.titleSmall,
                            subtitleColor = cs.primary,
                            leadingContent = {
                                Box(
                                    Modifier
                                        .size(8.dp)
                                        .clip(look.badgeShape)
                                        .background(cs.primary),
                                )
                                Spacer(Modifier.width(8.dp))
                            },
                        )
                    }
                }
            },
            bottomBar = {
                Box(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(cs.background)
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Surface(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("shell_orbital_dock"),
                        shape = capsuleShape,
                        color = cs.surfaceContainerHigh.copy(alpha = 0.92f),
                        border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.45f)),
                        tonalElevation = 6.dp,
                    ) {
                        AdaptiveCompactNavBar(
                            items = NavDestination.COMPACT_ITEMS,
                            selectedItem = state.selectedDestination.compactSelection(),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically,
                        ) { dest, itemModifier, isScrollable ->
                            val active = state.selectedDestination.compactSelection() == dest
                            val badgeCount = state.badgeCount(dest)
                            Column(
                                modifier =
                                itemModifier
                                    .minimumInteractiveComponentSize()
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .clip(capsuleShape)
                                    .background(if (active) cs.primaryContainer else Color.Transparent)
                                    .shellTabSelectable(
                                        selected = active,
                                        shape = capsuleShape,
                                        onClick = { state.onSelectDestination(dest) },
                                    ).padding(vertical = 6.dp, horizontal = if (isScrollable) 10.dp else 2.dp)
                                    .testTag("nav_tab_${dest.testTagKey}"),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                ShellBadgedTabIcon(
                                    destination = dest,
                                    badgeCount = badgeCount,
                                    tint = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                    iconSize = 18.dp,
                                    active = active,
                                )
                                Text(
                                    text = localizedTabLabel(dest, ShellTabLabelCasing.UPPERCASE),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = if (isScrollable) TextOverflow.Clip else TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            },
            content = content,
        )
    }
}

/** 8. Compact Dock: ultra-slim spatial rail & micro top header for maximum 3D viewport area. */
@Composable
private fun CompactDockShell(
    state: ShellChromeState,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxSize().background(cs.background)) {
        if (state.isWide) {
            ScrollableShellRail(
                baseWidth = 68.dp,
                modifier =
                Modifier
                    .fillMaxHeight()
                    .background(cs.surfaceContainerLow)
                    .testTag("shell_compact_rail"),
                contentPadding = PaddingValues(vertical = 6.dp, horizontal = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                for (dest in NavDestination.ALL_ITEMS) {
                    val active = state.isDestinationActive(dest)
                    val badgeCount = state.badgeCount(dest)
                    Column(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(if (active) cs.primaryContainer else Color.Transparent)
                            .shellTabSelectable(
                                selected = active,
                                shape = MaterialTheme.shapes.small,
                                onClick = { state.onSelectDestination(dest) },
                            ).padding(vertical = 6.dp, horizontal = 2.dp)
                            .testTag("nav_tab_${dest.testTagKey}"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        ShellBadgedTabIcon(
                            destination = dest,
                            badgeCount = badgeCount,
                            tint = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                            iconSize = 18.dp,
                            active = active,
                        )
                        Text(
                            text = localizedTabLabel(dest, useRailLabel = true),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                            maxLines = 2,
                            softWrap = true,
                            textAlign = TextAlign.Center,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            VerticalDivider(thickness = 0.75.dp, color = cs.outlineVariant)
        }

        ShellScaffoldFrame(
            state = state,
            modifier = Modifier.weight(1f),
            containerColor = cs.background,
            topBar = {
                ShellTopBarFrame(
                    host = state.host,
                    modifier = Modifier.background(cs.surfaceContainerLow),
                ) {
                    ShellHeaderRow(
                        state = state,
                        modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                        titleStyle = MaterialTheme.typography.titleSmall,
                    )
                    HorizontalDivider(thickness = 0.75.dp, color = cs.outlineVariant)
                }
            },
            bottomBar = {
                Column(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(cs.surfaceContainerLow)
                        .navigationBarsPadding()
                        .testTag("shell_compact_bar"),
                ) {
                    HorizontalDivider(thickness = 0.75.dp, color = cs.outlineVariant)
                    AdaptiveCompactNavBar(
                        items = NavDestination.COMPACT_ITEMS,
                        selectedItem = state.selectedDestination.compactSelection(),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) { dest, itemModifier, isScrollable ->
                        val active = state.selectedDestination.compactSelection() == dest
                        val badgeCount = state.badgeCount(dest)
                        Column(
                            modifier =
                            itemModifier
                                .minimumInteractiveComponentSize()
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(MaterialTheme.shapes.small)
                                .background(if (active) cs.primaryContainer else Color.Transparent)
                                .shellTabSelectable(
                                    selected = active,
                                    shape = MaterialTheme.shapes.small,
                                    onClick = { state.onSelectDestination(dest) },
                                ).padding(vertical = 4.dp, horizontal = if (isScrollable) 10.dp else 2.dp)
                                .testTag("nav_tab_${dest.testTagKey}"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            ShellBadgedTabIcon(
                                destination = dest,
                                badgeCount = badgeCount,
                                tint = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                iconSize = 18.dp,
                                active = active,
                            )
                            Text(
                                text = localizedTabLabel(dest),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                                overflow = if (isScrollable) TextOverflow.Clip else TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            },
            content = content,
        )
    }
}

/**
 * Shared segmented sub-view bar host used by both the main shell and [AdaptiveSplitCockpitPane].
 * Only renders when [screenKey] is in [ScreenSubViewRegistry.LIVE_SHELL_SCREENS] so screens with
 * local tabs or single-list layouts never display inert or duplicate bars.
 */
@Composable
internal fun SubViewBarHost(
    host: ViewerHost,
    screenKey: String?,
    modifier: Modifier = Modifier,
    hideOnLcars: Boolean = true,
) {
    if (screenKey == null || !ScreenSubViewRegistry.hasLiveShellConsumer(screenKey)) return
    val subEntries = remember(screenKey) { host.subViews.entriesFor(screenKey) }
    if (subEntries.isEmpty()) return

    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeSubId = subViewSelections[screenKey] ?: subEntries.first().id
    val isChat = screenKey == ScreenSubViewRegistry.SCREEN_CHAT
    val isInventory = screenKey == ScreenSubViewRegistry.SCREEN_INVENTORY
    val unreadLocal: Int
    val unreadImTotal: Int
    val unreadGroupTotal: Int
    if (isChat) {
        val chatUnread by host.session.chatUnreadState.collectAsState()
        val unreadNotices by host.session.unreadNoticeCount.collectAsState()
        unreadLocal = chatUnread.localCount
        unreadImTotal = chatUnread.messagesTotal
        unreadGroupTotal = chatUnread.groupTotal + unreadNotices
    } else {
        unreadLocal = 0
        unreadImTotal = 0
        unreadGroupTotal = 0
    }
    val inventoryInboxCount = if (isInventory) {
        val inv by host.session.inventory.collectAsState()
        inv.receivedItemsFolderId()?.let { inv.items[it]?.size ?: 0 } ?: 0
    } else {
        0
    }

    ThemedSegmentedSubViewBar(
        entries = subEntries,
        selectedId = activeSubId,
        onSelect = { selected ->
            host.subViews.select(screenKey, selected)
            if (isChat && selected == "local") {
                host.session.markLocalChatRead()
            }
        },
        modifier = modifier,
        hideOnLcars = hideOnLcars,
        labelProvider = { entry ->
            when (screenKey) {
                ScreenSubViewRegistry.SCREEN_CHAT -> when (entry.id) {
                    "local" -> stringResource(R.string.social_chat_local)
                    "im" -> stringResource(R.string.social_chat_messages)
                    else -> stringResource(R.string.social_chat_groups)
                }

                ScreenSubViewRegistry.SCREEN_INVENTORY -> when (entry.id) {
                    "all" -> stringResource(R.string.inventory_tab_all)
                    "recent" -> stringResource(R.string.inventory_tab_recent)
                    "worn" -> stringResource(R.string.inventory_tab_worn)
                    "inbox" -> stringResource(R.string.inventory_tab_inbox)
                    "library" -> stringResource(R.string.inventory_tab_library)
                    else -> entry.label
                }

                ScreenSubViewRegistry.SCREEN_OUTFITS -> when (entry.id) {
                    "outfits" -> stringResource(R.string.settings_outfits_appearance_outfits)
                    else -> stringResource(R.string.settings_outfits_appearance_body_shape)
                }

                else -> entry.label
            }
        },
        badgeCountProvider = { entry ->
            when (screenKey) {
                ScreenSubViewRegistry.SCREEN_CHAT -> when (entry.id) {
                    "local" -> unreadLocal
                    "im" -> unreadImTotal
                    else -> unreadGroupTotal
                }

                ScreenSubViewRegistry.SCREEN_INVENTORY -> if (entry.id == "inbox") {
                    inventoryInboxCount
                } else {
                    0
                }

                else -> 0
            }
        },
        badgeTagProvider = { entry ->
            when (screenKey) {
                ScreenSubViewRegistry.SCREEN_CHAT -> when (entry.id) {
                    "local" -> "chat_tab_local_badge"
                    "im" -> "chat_tab_messages_badge"
                    else -> "chat_tab_groups_badge"
                }

                ScreenSubViewRegistry.SCREEN_INVENTORY -> if (entry.id == "inbox") {
                    "inventory_tab_inbox_badge"
                } else {
                    null
                }

                else -> null
            }
        },
        testTagProvider = { entry ->
            when (screenKey) {
                ScreenSubViewRegistry.SCREEN_CHAT -> when (entry.id) {
                    "local" -> "chat_tab_local"
                    "im" -> "chat_tab_messages"
                    else -> "chat_tab_groups"
                }

                ScreenSubViewRegistry.SCREEN_PEOPLE -> "people_tab_${entry.id}"

                ScreenSubViewRegistry.SCREEN_RADAR -> "radar_tab_${entry.id}"

                ScreenSubViewRegistry.SCREEN_MAP -> "map_tab_${entry.id}"

                ScreenSubViewRegistry.SCREEN_INVENTORY -> "inventory_tab_${entry.id}"

                ScreenSubViewRegistry.SCREEN_MUTE_LIST -> "blocked_filter_${entry.id}"

                ScreenSubViewRegistry.SCREEN_PARCEL -> "parcel_tab_${entry.id}"

                ScreenSubViewRegistry.SCREEN_SEARCH -> "grid_search_tab_${entry.id}"

                ScreenSubViewRegistry.SCREEN_PROFILE -> "profile_tab_${entry.id}"

                ScreenSubViewRegistry.SCREEN_OUTFITS -> when (entry.id) {
                    "outfits" -> "outfits_tab_outfits"
                    else -> "outfits_tab_appearance"
                }

                else -> "subview_tab_${screenKey.lowercase()}_${entry.id}"
            }
        },
    )
}

/**
 * Resolves the canonical [ScreenSubViewRegistry] key for the active navigation destination,
 * shared between the LCARS spine rail and the unified shell-hosted [ThemedSegmentedSubViewBar].
 */
internal fun resolveSubViewKey(
    destination: NavDestination,
    activeMoreSubscreen: String?,
    activeWorldToolName: String?,
    activePeopleHubTab: String? = null,
): String? = when (destination) {
    NavDestination.CHAT -> ScreenSubViewRegistry.SCREEN_CHAT

    NavDestination.FRIENDS -> when (activePeopleHubTab) {
        PeopleHubTab.NEARBY.name -> ScreenSubViewRegistry.SCREEN_RADAR
        PeopleHubTab.GROUPS.name -> ScreenSubViewRegistry.SCREEN_GROUPS
        PeopleHubTab.CONTACTS.name -> null
        else -> ScreenSubViewRegistry.SCREEN_PEOPLE
    }

    NavDestination.RADAR -> ScreenSubViewRegistry.SCREEN_RADAR

    NavDestination.MAP -> ScreenSubViewRegistry.SCREEN_MAP

    // Self-managed 3D overlays (SCREEN_WORLD, SCREEN_BUILD) own their in-viewport chrome
    // and are explicitly excluded from persistent shell and spine sub-view bars.
    NavDestination.WORLD -> null

    NavDestination.INVENTORY -> ScreenSubViewRegistry.SCREEN_INVENTORY

    NavDestination.OUTFITS -> ScreenSubViewRegistry.SCREEN_OUTFITS

    NavDestination.OBJECTS -> ScreenSubViewRegistry.SCREEN_OBJECTS

    NavDestination.PARCEL -> ScreenSubViewRegistry.SCREEN_PARCEL

    NavDestination.TRANSACTIONS -> ScreenSubViewRegistry.SCREEN_TRANSACTIONS

    NavDestination.MUTE_LIST -> ScreenSubViewRegistry.SCREEN_MUTE_LIST

    NavDestination.MORE -> when (activeMoreSubscreen) {
        "INVENTORY" -> ScreenSubViewRegistry.SCREEN_INVENTORY
        "OUTFITS" -> ScreenSubViewRegistry.SCREEN_OUTFITS
        "GRID_SEARCH" -> ScreenSubViewRegistry.SCREEN_SEARCH
        "AREA_SEARCH" -> ScreenSubViewRegistry.SCREEN_OBJECTS
        "GROUPS" -> ScreenSubViewRegistry.SCREEN_GROUPS
        "PARCEL" -> ScreenSubViewRegistry.SCREEN_PARCEL
        "TRANSACTIONS" -> ScreenSubViewRegistry.SCREEN_TRANSACTIONS
        "TELEPORT" -> ScreenSubViewRegistry.SCREEN_TELEPORT
        "BLOCKED" -> ScreenSubViewRegistry.SCREEN_MUTE_LIST
        "SETTINGS" -> ScreenSubViewRegistry.SCREEN_SETTINGS
        "CACHE" -> ScreenSubViewRegistry.SCREEN_CACHE
        "NOTICES" -> ScreenSubViewRegistry.SCREEN_NOTICES
        "PROFILE" -> ScreenSubViewRegistry.SCREEN_PROFILE
        "DIAGNOSTICS" -> ScreenSubViewRegistry.SCREEN_DIAGNOSTICS
        "OFFLINE_GRID" -> ScreenSubViewRegistry.SCREEN_OFFLINE_GRID
        "GRID_CONSOLE" -> ScreenSubViewRegistry.SCREEN_GRID_CONSOLE
        else -> null
    }
}

/**
 * Global outer-shell Lovense consent banner is suppressed on [NavDestination.WORLD] where
 * [WorldHudBannerQueue] renders a single coordinated top-center banner, while remaining
 * active on non-World destinations (CHAT, INVENTORY, MORE, etc.).
 */
internal fun shouldShowRootLovenseConsentBanner(
    isZen: Boolean,
    destination: NavDestination,
): Boolean = !isZen && destination != NavDestination.WORLD

/**
 * Global outer-shell Auto-Pilot chip is suppressed on [NavDestination.WORLD] (handled by
 * [WorldHudBannerQueue]), as well as RADAR and FRIENDS where inline navigation strips exist,
 * while remaining active on non-World destinations (CHAT, INVENTORY, MORE, etc.).
 */
internal fun shouldShowRootAutoPilotChip(
    isZen: Boolean,
    destination: NavDestination,
): Boolean = !isZen &&
    destination != NavDestination.WORLD &&
    destination != NavDestination.RADAR &&
    destination != NavDestination.FRIENDS

/**
 * Global outer-shell [PlacesDrawer] modal overlay is suppressed on [NavDestination.WORLD] where
 * [WorldScreen] hosts [PlacesDrawer] non-modally inside `world_docked_tool_host`, while remaining
 * active as a modal fallback on non-World destinations (MAP, MORE, etc.).
 */
internal fun shouldShowRootPlacesDrawerOverlay(
    placesDrawerOpen: Boolean,
    destination: NavDestination,
): Boolean = placesDrawerOpen && destination != NavDestination.WORLD

/**
 * Determines whether `worldViewport` should remain composed in `Root`.
 * Unmounts the 3D viewport once the background grace timer expires while [appInForeground] is false
 * and [keepWorldInBackground] is false, so `WorldScreen`'s `DisposableEffect(renderer)` invokes
 * `renderer.destroy()` for both Filament and OpenGL ES backends.
 */
internal fun shouldMountWorldViewport(
    isWorldDestination: Boolean,
    worldVisited: Boolean,
    keepWorldInBackground: Boolean,
    appInForeground: Boolean,
    backgroundWorldTeardownActive: Boolean,
): Boolean {
    if (!appInForeground && !keepWorldInBackground && backgroundWorldTeardownActive) {
        return false
    }
    return isWorldDestination || (keepWorldInBackground && worldVisited)
}
