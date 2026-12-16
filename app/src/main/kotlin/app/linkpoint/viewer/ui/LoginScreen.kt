package app.linkpoint.viewer.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SwitchAccount
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.ViewerIdentity
import app.linkpoint.core.diagnostics.BugReport
import app.linkpoint.core.diagnostics.BugReportSeverity
import app.linkpoint.core.diagnostics.BugReportStatus
import app.linkpoint.core.login.DestinationKind
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.net.AutoReconnectState
import app.linkpoint.core.tools.PairingPayload
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.viewer.AppVersion
import app.linkpoint.viewer.LocalGridRuntime
import app.linkpoint.viewer.LocalGridStatus
import app.linkpoint.viewer.LoginUi
import app.linkpoint.viewer.PendingInboundUpload
import app.linkpoint.viewer.PendingShortcutAction
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.CachedFavoriteLandmark
import app.linkpoint.viewer.data.SavedAccountProfile
import app.linkpoint.viewer.locale.AppLanguages
import app.linkpoint.viewer.locale.AppLocaleController
import app.linkpoint.viewer.security.BiometricAuthResult
import app.linkpoint.viewer.security.BiometricGate
import app.linkpoint.viewer.security.BiometricGatePolicy
import app.linkpoint.viewer.security.GateDecision
import app.linkpoint.viewer.theme.CardStyle
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LocalCrtEffectsEnabled
import app.linkpoint.viewer.theme.LocalGlassEffectsEnabled
import app.linkpoint.viewer.theme.LocalLargeTypeEnabled
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.LoginHeaderStyle
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.effectiveFontScale
import app.linkpoint.viewer.ui.components.ChamferedCornerShape
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.MacAquaTrafficLights
import app.linkpoint.viewer.ui.components.MasterAudioMuteButton
import app.linkpoint.viewer.ui.components.PredictiveBackContentHost
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCheckboxRow
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.WinampEqVisualizer
import app.linkpoint.viewer.ui.components.XmbSilkWaveBackdrop
import app.linkpoint.viewer.ui.components.bevel3DFrame
import app.linkpoint.viewer.ui.components.frutigerAeroGloss
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointAutofill
import app.linkpoint.viewer.ui.components.linkpointFieldError
import app.linkpoint.viewer.ui.components.linkpointHeading
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.macAquaPinstripe
import app.linkpoint.viewer.ui.components.themedLiquidGlass
import app.linkpoint.viewer.ui.crystal.CrystalLoader
import app.linkpoint.viewer.ui.crystal.CrystalLoaderVariant
import app.linkpoint.viewer.ui.logo.LinkpointLogo
import app.linkpoint.viewer.ui.qr.ScannedLocalRegionConfirmDialog
import app.linkpoint.viewer.ui.qr.rememberQrScannerLauncher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private enum class StartupOverlay { NONE, SOUND, SETTINGS, CONTROLS, DEVELOPER_SETTINGS, DIAGNOSTICS, MCP_AGENT, OFFLINE_HUB }
private enum class CompactLoginPane { SIGN_IN, SPLASH }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LoginScreen(host: ViewerHost) {
    val prefs = host.prefs
    val ui by host.loginUi.collectAsState()
    val localGridStatus by LocalGridRuntime.status.collectAsState()
    val disconnectNotice by host.lastDisconnectNotice.collectAsState()
    val hasRetainedDisconnectChat by host.hasRetainedDisconnectChat.collectAsState()
    var showDisconnectChatSheet by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(disconnectNotice, hasRetainedDisconnectChat) {
        if (disconnectNotice == null || !hasRetainedDisconnectChat) {
            showDisconnectChatSheet = false
        }
    }
    val autoReconnectState by host.autoReconnectState.collectAsState()
    val paletteKey by host.palette.collectAsState()
    val layoutKey by host.layout.collectAsState()
    val appLanguageTag by host.appLanguageTag.collectAsState()
    val pendingCrash by host.bugReporter.pendingCrashPrompt.collectAsState()
    val savedReports by host.bugReporter.reports.collectAsState()
    val layout = LocalLinkpointLayout.current
    val crtEnabled = LocalCrtEffectsEnabled.current
    val cs = MaterialTheme.colorScheme

    val customGrids by host.customGrids.collectAsState()
    val savedAccounts by host.savedAccounts.collectAsState()
    val cachedFavoritesRevision by host.cachedFavoritesRevision.collectAsState()
    val outfitThumbnailRevision by host.outfitThumbnailRevision.collectAsState()
    val hostRecentTeleports by host.recentTeleportLocations.collectAsState()
    val biometricAccountUnlockEnabled by host.biometricSavedAccountUnlockEnabled.collectAsState()
    val context = LocalContext.current
    val presetGrids = remember { Grid.ALL }
    var gridKey by rememberSaveable { mutableStateOf(prefs.gridKey) }
    val grid = remember(gridKey, customGrids) { Grid.byKey(gridKey, customGrids) }
    val passwordOptional = LoginMfaUiLogic.isPasswordOptional(grid.key)
    var name by rememberSaveable { mutableStateOf(prefs.rememberedName) }
    var rememberMe by rememberSaveable { mutableStateOf(prefs.remember) }
    var savePassword by rememberSaveable { mutableStateOf(prefs.savePasswordEnabled) }
    val initialAccountKey = "$gridKey|$name"
    val initialDraft = remember { host.currentLoginFormDraft(initialAccountKey) }
    var unlockedAccountKey by remember { mutableStateOf(initialDraft?.unlockedAccountKey) }
    var biometricUnlockError by remember { mutableStateOf<String?>(null) }
    var hasSavedPasswordForAccount by remember { mutableStateOf(prefs.hasSavedPassword(gridKey, name)) }
    var password by remember {
        if (initialDraft != null) {
            mutableStateOf(initialDraft.password)
        } else {
            val gateDecision = BiometricGatePolicy.evaluateSavedAccountGate(
                enabled = biometricAccountUnlockEnabled,
                hasSavedCredential = hasSavedPasswordForAccount,
                capability = BiometricGate.capability(context),
            )
            mutableStateOf(
                if (gateDecision is GateDecision.RequirePrompt) "" else prefs.savedPassword(gridKey, name),
            )
        }
    }
    var passwordVisible by remember { mutableStateOf(initialDraft?.passwordVisible ?: false) }
    var passwordEditedManually by remember { mutableStateOf(initialDraft?.passwordEditedManually ?: false) }
    var start by rememberSaveable { mutableStateOf(prefs.startLocation) }
    val favoriteOptions = remember(gridKey, name, cachedFavoritesRevision, savedAccounts) {
        LoginStartSelectorLogic.buildFavoriteOptions(prefs.loadCachedFavoriteLandmarks(gridKey, name))
    }
    val recentOptions = remember(gridKey, hostRecentTeleports) {
        LoginStartSelectorLogic.buildRecentOptions(prefs.loadRecentTeleportLocations(gridKey))
    }
    var selectedFavoriteName by rememberSaveable {
        mutableStateOf(
            LoginStartSelectorLogic.matchFavorite(prefs.startLocation, favoriteOptions)?.title,
        )
    }
    var customStartMode by rememberSaveable {
        mutableStateOf(
            prefs.startLocation.startsWith("uri:", ignoreCase = true) &&
                LoginStartSelectorLogic.matchFavorite(prefs.startLocation, favoriteOptions) == null &&
                LoginStartSelectorLogic.matchRecent(prefs.startLocation, recentOptions) == null,
        )
    }
    var customStartInput by rememberSaveable {
        mutableStateOf(
            if (customStartMode && prefs.startLocation.startsWith("uri:", ignoreCase = true)) {
                SlurlParser.parse(prefs.startLocation)?.toCoordinatePath()
                    ?: prefs.startLocation.removePrefix("uri:").replace('&', '/')
            } else {
                ""
            },
        )
    }
    var selectedDest by remember {
        mutableStateOf(
            resolveRestoredDestination(
                customStartMode = customStartMode,
                customStartInput = customStartInput,
                start = start,
            ),
        )
    }
    val pendingLoginDest by host.pendingLoginDestination.collectAsState()
    val pendingInboundUpload by host.pendingInboundUpload.collectAsState()
    val pendingInboundTextShare by host.pendingInboundTextShare.collectAsState()
    val pendingShortcutAction by host.pendingShortcutAction.collectAsState()
    var mfa by rememberSaveable { mutableStateOf("") }
    var lastAccountKey by rememberSaveable { mutableStateOf("$gridKey|$name") }
    // TPV compliance: the grid's Terms of Service must be presented and explicitly
    // accepted before login may assert agree_to_tos. Acceptance is per grid and persisted.
    var tosAccepted by rememberSaveable { mutableStateOf(prefs.tosAccepted(gridKey)) }
    var menu by remember { mutableStateOf(false) }
    var showAddGridDialog by rememberSaveable { mutableStateOf(false) }
    var pendingRemoveAccount by remember { mutableStateOf<Pair<SavedAccountProfile, String>?>(null) }
    var scannedCustomGridUri by rememberSaveable { mutableStateOf("") }
    var scannedCustomGridLabel by rememberSaveable { mutableStateOf("") }
    var startMenu by remember { mutableStateOf(false) }
    var showAppearance by rememberSaveable { mutableStateOf(false) }
    var showLanguagePicker by rememberSaveable { mutableStateOf(false) }
    var startupOverlay by rememberSaveable { mutableStateOf(StartupOverlay.NONE) }
    var openedDiagnosticsDirectly by rememberSaveable { mutableStateOf(false) }
    var openedFromDeveloperSettings by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(startupOverlay) {
        host.reportStartupOverlay(startupOverlay.name)
    }
    val mcpOverlayReq by host.pendingStartupOverlayNavigation.collectAsState()
    LaunchedEffect(mcpOverlayReq) {
        val req = mcpOverlayReq ?: return@LaunchedEffect
        StartupOverlay.entries.firstOrNull { it.name.equals(req.second, ignoreCase = true) }?.let { target ->
            if (target == StartupOverlay.DIAGNOSTICS) {
                openedDiagnosticsDirectly = true
            }
            if (target == StartupOverlay.MCP_AGENT) {
                openedFromDeveloperSettings = false
            }
            startupOverlay = target
        }
        host.consumeStartupOverlayNavigation(req.first)
    }
    var compactPane by rememberSaveable { mutableStateOf(CompactLoginPane.SIGN_IN) }
    val working = ui is LoginUi.Working
    val focusManager = LocalFocusManager.current

    LaunchedEffect(working) {
        if (working) {
            pendingRemoveAccount = null
        }
    }

    LaunchedEffect(pendingLoginDest, customGrids) {
        val dest = pendingLoginDest ?: return@LaunchedEffect
        SlurlParser.resolveGridKey(dest.gridHost, customGrids)?.let { gridKey = it }
        selectedDest = dest
        selectedFavoriteName = null
        customStartMode = true
        customStartInput = dest.toCoordinatePath()
        start = dest.toStartLocationUri()
        compactPane = CompactLoginPane.SIGN_IN
        host.consumePendingLoginDestination()
    }

    LaunchedEffect(pendingShortcutAction) {
        if (pendingShortcutAction is PendingShortcutAction.TeleportHome) {
            customStartMode = false
            start = "home"
            compactPane = CompactLoginPane.SIGN_IN
        }
    }

    LaunchedEffect(gridKey) {
        tosAccepted = prefs.tosAccepted(gridKey)
    }

    val requestSavedAccountUnlock: (String, String) -> Unit = { targetGridKey, targetName ->
        biometricUnlockError = null
        val targetKey = "$targetGridKey|$targetName"
        val hasStored = prefs.hasSavedPassword(targetGridKey, targetName)
        val decision = BiometricGatePolicy.evaluateSavedAccountGate(
            enabled = biometricAccountUnlockEnabled,
            hasSavedCredential = hasStored,
            capability = BiometricGate.capability(context),
        )
        when (decision) {
            GateDecision.AllowDirectly,
            is GateDecision.FallbackUnavailable,
            -> {
                unlockedAccountKey = targetKey
                val stored = prefs.savedPassword(targetGridKey, targetName)
                if (stored.isNotEmpty()) {
                    password = stored
                    passwordEditedManually = false
                }
            }

            GateDecision.RequirePrompt -> {
                BiometricGate.authenticate(
                    context = context,
                    title = context.getString(R.string.shell_login_biometric_title),
                    subtitle = context.getString(R.string.shell_login_biometric_subtitle, targetName),
                ) { authResult ->
                    when (authResult) {
                        BiometricAuthResult.Succeeded,
                        is BiometricAuthResult.NotAvailable,
                        -> {
                            unlockedAccountKey = targetKey
                            val stored = prefs.savedPassword(targetGridKey, targetName)
                            if (stored.isNotEmpty()) {
                                password = stored
                                passwordEditedManually = false
                            }
                            biometricUnlockError = null
                        }

                        BiometricAuthResult.Cancelled -> {
                            biometricUnlockError = context.getString(R.string.shell_login_biometric_cancelled)
                        }

                        is BiometricAuthResult.Failed -> {
                            biometricUnlockError = context.getString(
                                R.string.shell_login_biometric_failed,
                                authResult.message,
                            )
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(gridKey, name, biometricAccountUnlockEnabled) {
        val currentAccountKey = "$gridKey|$name"
        val accountChanged = lastAccountKey != currentAccountKey
        lastAccountKey = currentAccountKey
        if (accountChanged) {
            host.clearLoginFormDraft()
            if (unlockedAccountKey != currentAccountKey) {
                unlockedAccountKey = null
            }
        }
        val hasStored = prefs.hasSavedPassword(gridKey, name)
        hasSavedPasswordForAccount = hasStored
        val decision = BiometricGatePolicy.evaluateSavedAccountGate(
            enabled = biometricAccountUnlockEnabled,
            hasSavedCredential = hasStored,
            capability = BiometricGate.capability(context),
        )
        if (hasStored) {
            if (decision is GateDecision.RequirePrompt && unlockedAccountKey != currentAccountKey) {
                if (!passwordEditedManually) {
                    password = ""
                }
            } else {
                val stored = prefs.savedPassword(gridKey, name)
                hasSavedPasswordForAccount = stored.isNotEmpty()
                if (!passwordEditedManually) {
                    if (stored.isNotEmpty()) {
                        password = stored
                        passwordEditedManually = false
                    } else {
                        password = ""
                    }
                }
            }
        } else if (!passwordEditedManually) {
            password = ""
        }
        if (accountChanged) {
            mfa = ""
            if (!customStartMode && start.startsWith("uri:", ignoreCase = true)) {
                val matchedFav = LoginStartSelectorLogic.matchFavorite(start, favoriteOptions)
                if (matchedFav != null) {
                    selectedFavoriteName = matchedFav.title
                } else {
                    selectedFavoriteName = null
                    if (LoginStartSelectorLogic.matchRecent(start, recentOptions) == null) {
                        start = "last"
                        selectedDest = null
                    }
                }
            }
            biometricUnlockError = null
            host.clearLoginPrompt()
        }
    }

    LaunchedEffect(gridKey, name, password, passwordVisible, passwordEditedManually, unlockedAccountKey) {
        host.updateLoginFormDraft(
            accountKey = "$gridKey|$name",
            password = password,
            passwordVisible = passwordVisible,
            passwordEditedManually = passwordEditedManually,
            unlockedAccountKey = unlockedAccountKey,
        )
    }

    LaunchedEffect(ui) {
        val mfaUi = ui as? LoginUi.NeedsMfa
        if (mfaUi != null && mfaUi.rejectedCode) {
            mfa = ""
        }
    }

    val offlineAccountCandidates = remember(savedAccounts, gridKey, name, customGrids) {
        OfflineCompanionHubLogic.buildAccountOptions(
            savedAccounts = savedAccounts,
            currentGridKey = gridKey,
            currentResidentName = name,
            customGrids = customGrids,
            canonicalScopeResolver = { gKey, rName ->
                prefs.canonicalAccountScope(gKey, rName, customGrids)
            },
        )
    }
    val hasOfflineData by produceState(
        initialValue = false,
        keys = arrayOf(
            offlineAccountCandidates,
            cachedFavoritesRevision,
            hostRecentTeleports,
            outfitThumbnailRevision,
        ),
    ) {
        value = withContext(Dispatchers.IO) {
            OfflineCompanionHubLogic.hasAnyOfflineData(
                accounts = offlineAccountCandidates,
                prefs = prefs,
                chatLogStore = host.chatLogStore,
                outfitLookbookStore = host.outfitLookbookStore,
            )
        }
    }

    val navigateStartupOverlayBack: () -> Unit = {
        startupOverlay = when (startupOverlay) {
            StartupOverlay.DIAGNOSTICS -> {
                when {
                    openedDiagnosticsDirectly -> {
                        openedDiagnosticsDirectly = false
                        StartupOverlay.NONE
                    }

                    openedFromDeveloperSettings -> {
                        openedFromDeveloperSettings = false
                        StartupOverlay.DEVELOPER_SETTINGS
                    }

                    else -> StartupOverlay.SETTINGS
                }
            }

            StartupOverlay.MCP_AGENT -> {
                if (openedFromDeveloperSettings) {
                    openedFromDeveloperSettings = false
                    StartupOverlay.DEVELOPER_SETTINGS
                } else {
                    StartupOverlay.NONE
                }
            }

            StartupOverlay.CONTROLS, StartupOverlay.DEVELOPER_SETTINGS -> StartupOverlay.SETTINGS

            StartupOverlay.SOUND, StartupOverlay.SETTINGS, StartupOverlay.OFFLINE_HUB -> StartupOverlay.NONE

            StartupOverlay.NONE -> StartupOverlay.NONE
        }
    }

    if (startupOverlay != StartupOverlay.NONE) {
        val overlayTitle = when (startupOverlay) {
            StartupOverlay.SOUND -> stringResource(R.string.shell_login_overlay_sound)
            StartupOverlay.SETTINGS -> stringResource(R.string.shell_login_overlay_settings)
            StartupOverlay.CONTROLS -> stringResource(R.string.shell_login_overlay_controls)
            StartupOverlay.DEVELOPER_SETTINGS -> stringResource(R.string.shell_login_overlay_developer_settings)
            StartupOverlay.DIAGNOSTICS -> stringResource(R.string.shell_login_overlay_diagnostics)
            StartupOverlay.MCP_AGENT -> stringResource(R.string.shell_login_overlay_mcp_agent)
            StartupOverlay.OFFLINE_HUB -> stringResource(R.string.shell_login_overlay_offline_hub)
            StartupOverlay.NONE -> ""
        }
        PredictiveBackContentHost(
            enabled = true,
            onBack = navigateStartupOverlayBack,
            modifier = Modifier.fillMaxSize(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(cs.background)
                    .safeAreaChromePadding(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ThemedIconButton(
                        onClick = navigateStartupOverlayBack,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("startup_settings_back"),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.shell_login_back_cd))
                    }
                    Text(
                        text = overlayTitle,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.linkpointHeading(),
                    )
                }
                HorizontalDivider(color = cs.outlineVariant)
                when (startupOverlay) {
                    StartupOverlay.SOUND -> SoundScreen(host)

                    StartupOverlay.SETTINGS -> SettingsScreen(
                        host = host,
                        onOpenControls = { startupOverlay = StartupOverlay.CONTROLS },
                        onOpenDeveloperSettings = { startupOverlay = StartupOverlay.DEVELOPER_SETTINGS },
                    )

                    StartupOverlay.CONTROLS -> ControlsSettingsScreen(host)

                    StartupOverlay.DEVELOPER_SETTINGS -> DeveloperSettingsScreen(
                        host = host,
                        onOpenBugReports = {
                            openedDiagnosticsDirectly = false
                            openedFromDeveloperSettings = true
                            startupOverlay = StartupOverlay.DIAGNOSTICS
                        },
                        onOpenMcpAgent = {
                            openedFromDeveloperSettings = true
                            startupOverlay = StartupOverlay.MCP_AGENT
                        },
                    )

                    StartupOverlay.DIAGNOSTICS -> DiagnosticsAndBugReportsContent(host)

                    StartupOverlay.MCP_AGENT -> McpControlCenterScreen(host)

                    StartupOverlay.OFFLINE_HUB -> OfflineCompanionHubScreen(
                        host = host,
                        currentGridKey = gridKey,
                        currentResidentName = name,
                        onConnectAndTeleport = { account, item ->
                            val targetGrid = Grid.byKey(account.gridKey, customGrids)
                            val targetAccountKey = "${account.gridKey}|${account.residentName}"
                            val switchingAccount = !gridKey.equals(account.gridKey, ignoreCase = true) ||
                                !name.equals(account.residentName, ignoreCase = true)
                            if (switchingAccount) {
                                host.clearRetainedChat()
                                showDisconnectChatSheet = false
                            }
                            gridKey = account.gridKey
                            prefs.gridKey = account.gridKey
                            name = account.residentName
                            compactPane = CompactLoginPane.SIGN_IN
                            selectedDest = item.destination
                            start = item.startLocationUri
                            val targetFavorites = LoginStartSelectorLogic.buildFavoriteOptions(
                                prefs.loadCachedFavoriteLandmarks(account.gridKey, account.residentName),
                            )
                            val targetRecents = LoginStartSelectorLogic.buildRecentOptions(
                                prefs.loadRecentTeleportLocations(account.gridKey),
                            )
                            val matchedFav = LoginStartSelectorLogic.matchFavorite(item.startLocationUri, targetFavorites)
                            val matchedRecent = LoginStartSelectorLogic.matchRecent(item.startLocationUri, targetRecents)
                            selectedFavoriteName = if (item.isFavorite) {
                                matchedFav?.title ?: item.title
                            } else {
                                null
                            }
                            if (matchedFav == null && matchedRecent == null) {
                                customStartMode = true
                                customStartInput = item.destination.toCoordinatePath()
                            } else {
                                customStartMode = false
                                customStartInput = ""
                            }
                            startupOverlay = StartupOverlay.NONE

                            val hasStoredCred = prefs.hasSavedPassword(targetGrid.key, account.residentName)
                            val gateDecision = BiometricGatePolicy.evaluateSavedAccountGate(
                                enabled = biometricAccountUnlockEnabled,
                                hasSavedCredential = hasStoredCred,
                                capability = BiometricGate.capability(context),
                            )
                            val alreadyUnlocked = unlockedAccountKey == targetAccountKey
                            val effectiveTos = !LoginMfaUiLogic.requiresTermsAcceptance(targetGrid.key) ||
                                prefs.tosAccepted(targetGrid.key)
                            val resolvedPassword = if (gateDecision is GateDecision.RequirePrompt && !alreadyUnlocked) {
                                ""
                            } else if (hasStoredCred) {
                                prefs.savedPassword(targetGrid.key, account.residentName)
                            } else if (!switchingAccount) {
                                password
                            } else {
                                ""
                            }
                            if (gateDecision is GateDecision.RequirePrompt && !alreadyUnlocked) {
                                password = ""
                                passwordEditedManually = false
                                biometricUnlockError = null
                            } else if (resolvedPassword.isNotEmpty()) {
                                password = resolvedPassword
                                passwordEditedManually = false
                            }
                            val canAutoLogin = OfflineCompanionHubLogic.canAutoStartLogin(
                                isWorking = working,
                                grid = targetGrid,
                                tosAccepted = effectiveTos,
                                loginUi = ui,
                                biometricDecision = gateDecision,
                                isAccountAlreadyUnlocked = alreadyUnlocked,
                                hasUsablePassword = resolvedPassword.isNotEmpty(),
                            )
                            if (canAutoLogin) {
                                host.login(
                                    targetGrid,
                                    account.residentName,
                                    resolvedPassword,
                                    rememberMe,
                                    item.startLocationUri,
                                    "",
                                    savePassword,
                                    effectiveTos,
                                )
                            }
                        },
                    )

                    StartupOverlay.NONE -> Unit
                }
            }
        }
        return
    }

    val loginFormCard: @Composable (Modifier) -> Unit = { containerMod ->
        val formContent: @Composable ColumnScope.() -> Unit = {
            val uriHandler = LocalUriHandler.current
            val brandHeader = if (layout.uppercaseHeaders) "LINKPOINT" else "Linkpoint"
            val look = LocalLinkpointLook.current
            when (look.loginHeaderStyle) {
                LoginHeaderStyle.LCARS_ELBOW -> {
                    Row(
                        modifier = Modifier.fillMaxWidth().height(20.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(
                            Modifier
                                .width(56.dp)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(topStart = layout.cornerMedium, bottomStart = layout.cornerMedium / 3))
                                .background(cs.primary),
                        )
                        Box(Modifier.weight(1f).fillMaxHeight().background(cs.secondary))
                        Box(
                            Modifier
                                .width(30.dp)
                                .fillMaxHeight()
                                .clip(look.navIndicatorShape)
                                .background(cs.tertiary),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }

                LoginHeaderStyle.EDITORIAL_RULES -> {
                    HorizontalDivider(thickness = 2.dp, color = cs.onBackground)
                    Spacer(Modifier.height(2.dp))
                    HorizontalDivider(thickness = 0.5.dp, color = cs.outlineVariant)
                    Spacer(Modifier.height(8.dp))
                }

                LoginHeaderStyle.TERMINAL_BANNER -> {
                    Text(
                        text = stringResource(R.string.shell_login_grid_authentication_terminal),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.primary,
                    )
                }

                LoginHeaderStyle.ORBITAL_BEACON -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            Modifier
                                .size(8.dp)
                                .clip(look.badgeShape)
                                .background(cs.primary),
                        )
                        Text(
                            text = stringResource(R.string.shell_login_orbital_cockpit_link),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.primary,
                        )
                    }
                }

                LoginHeaderStyle.PIP_BOY_CONSOLE -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("login_header_pipboy"),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.shell_login_linkpoint_os_sign_in),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.primary,
                            )
                            Text(
                                text = stringResource(
                                    if (crtEnabled) R.string.shell_login_crt_on else R.string.shell_login_crt_off,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.secondary,
                            )
                        }
                        HorizontalDivider(thickness = 1.5.dp, color = cs.primary.copy(alpha = 0.72f))
                    }
                }

                LoginHeaderStyle.STARGATE_CHEVRONS -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("login_header_stargate"),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            repeat(7) { idx ->
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(if (idx == 3) 6.dp else 4.dp)
                                        .clip(RoundedCornerShape(layout.cornerSmall / 2))
                                        .background(
                                            if (idx == 0 || idx == 3 || idx == 6) {
                                                cs.primary
                                            } else {
                                                cs.secondary.copy(alpha = 0.55f)
                                            },
                                        ),
                                )
                            }
                        }
                        Text(
                            text = stringResource(R.string.shell_login_sgc_dialing_console_grid_link),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.primary,
                        )
                    }
                }

                LoginHeaderStyle.LIQUID_GLASS_PILL -> {
                    Surface(
                        shape = look.badgeShape,
                        color = cs.primaryContainer.copy(alpha = 0.52f),
                        border = BorderStroke(1.dp, cs.onSurface.copy(alpha = 0.18f)),
                        modifier = Modifier.testTag("login_header_liquid_glass"),
                    ) {
                        Text(
                            text = stringResource(R.string.shell_login_liquid_glass_grid_access),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                    }
                }

                LoginHeaderStyle.M3_EXPRESSIVE_PILL -> {
                    Surface(
                        shape = look.badgeShape,
                        color = cs.primaryContainer,
                        modifier = Modifier.testTag("login_header_m3_expressive"),
                    ) {
                        Text(
                            text = stringResource(R.string.shell_login_expressive_viewer),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                    }
                }

                LoginHeaderStyle.WINAMP_DECK -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("login_header_winamp"),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(cs.surfaceContainerHighest)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.shell_login_winamp_linkpoint_deck),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Black,
                                color = cs.primary,
                            )
                            Text(
                                text = stringResource(R.string.shell_login_128kbps),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.secondary,
                            )
                        }
                        WinampEqVisualizer(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(16.dp),
                            bars = 14,
                        )
                    }
                }

                LoginHeaderStyle.WIN95_TITLEBAR -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(cs.primary)
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                            .testTag("login_header_win95"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.shell_login_linkpoint_95_grid_sign_in),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = cs.onPrimary,
                        )
                    }
                }

                LoginHeaderStyle.FRUTIGER_AERO_GLOSS -> {
                    Box(
                        modifier = Modifier
                            .frutigerAeroGloss(cornerRadius = 20.dp, tint = cs.primaryContainer)
                            .padding(horizontal = 12.dp, vertical = 5.dp)
                            .testTag("login_header_frutiger_aero"),
                    ) {
                        Text(
                            text = stringResource(R.string.shell_login_aero_glass_grid_access),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onPrimaryContainer,
                        )
                    }
                }

                LoginHeaderStyle.PSP_XMB_DOT -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("login_header_psp_xmb"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(look.badgeShape)
                                .background(cs.primary),
                        )
                        Text(
                            text = stringResource(R.string.shell_login_xmb_cross_media_grid_access),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }

                LoginHeaderStyle.MAC_AQUA_TITLEBAR -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .macAquaPinstripe()
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .testTag("login_header_mac_aqua"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        MacAquaTrafficLights()
                        Text(
                            text = stringResource(R.string.shell_login_linkpoint_aqua_sign_in),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                        )
                    }
                }

                LoginHeaderStyle.SWISS_GRID_RULE -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("login_header_swiss"),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .background(cs.primary),
                        )
                        Text(
                            text = stringResource(R.string.shell_login_swiss_grid_access),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = cs.onSurface,
                        )
                        HorizontalDivider(thickness = 1.dp, color = look.headerDividerColor)
                    }
                }

                LoginHeaderStyle.BRUTALIST_BLOCK -> {
                    Surface(
                        shape = look.cardShape,
                        color = look.headerBackground,
                        border = BorderStroke(look.controlBorderWidth, look.controlBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("login_header_brutalist"),
                    ) {
                        Text(
                            text = stringResource(R.string.shell_login_brutalist_grid_access),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = look.headerForeground,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }

                LoginHeaderStyle.SKEUOMORPH_BEZEL -> {
                    Surface(
                        shape = look.tileShape,
                        color = look.headerBackground,
                        border = look.cardBorder,
                        tonalElevation = 2.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("login_header_skeuomorph"),
                    ) {
                        Text(
                            text = stringResource(R.string.shell_login_skeuomorph_grid_access),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = look.headerForeground,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }

                LoginHeaderStyle.CYBERPUNK_HUD -> {
                    Surface(
                        shape = look.cardShape,
                        color = look.headerBackground,
                        border = BorderStroke(1.25.dp, cs.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("login_header_cyberpunk"),
                    ) {
                        Text(
                            text = stringResource(R.string.shell_login_cyberpunk_grid_access),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = look.headerForeground,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }

                LoginHeaderStyle.DOCK_PILL -> {
                    Surface(
                        shape = look.badgeShape,
                        color = look.headerBackground,
                        border = BorderStroke(1.dp, look.headerDividerColor),
                        modifier = Modifier.testTag("login_header_polished"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(cs.primary),
                            )
                            Text(
                                text = "${layout.name} · ${stringResource(R.string.shell_login_tab_sign_in)}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = look.headerForeground,
                            )
                        }
                    }
                }

                LoginHeaderStyle.COMPACT_STRIP -> {
                    Surface(
                        shape = look.cardShape,
                        color = look.headerBackground,
                        border = BorderStroke(1.dp, look.headerDividerColor),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("login_header_compact"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = layout.name,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = look.headerForeground,
                            )
                            Text(
                                text = stringResource(R.string.shell_login_tab_sign_in),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.primary,
                            )
                        }
                    }
                }

                LoginHeaderStyle.ART_DECO_RULE -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("login_header_artdeco"),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        HorizontalDivider(thickness = 1.dp, color = cs.primary)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = layout.name.uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = cs.primary,
                            )
                            Text(
                                text = stringResource(R.string.shell_login_tab_sign_in).uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = look.headerDividerColor)
                    }
                }

                LoginHeaderStyle.METRO_PIVOT -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("login_header_metro"),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .background(cs.primary),
                        )
                        Text(
                            text = stringResource(R.string.shell_login_tab_sign_in),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.primary,
                        )
                    }
                }

                LoginHeaderStyle.NONE -> Unit
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                LinkpointLogo(modifier = Modifier.size(78.dp))
                Column(Modifier.weight(1f)) {
                    val context = LocalContext.current
                    val appVersion = remember(context) { AppVersion.read(context) }
                    Text(
                        text = brandHeader,
                        style = MaterialTheme.typography.headlineMedium,
                        color = cs.primary,
                        modifier = Modifier.linkpointHeading(),
                    )
                    Text(
                        text = "${ViewerIdentity.CHANNEL} ${appVersion.versionName}",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(4.dp))

            val requiresTos = LoginMfaUiLogic.requiresTermsAcceptance(grid.key)
            val effectiveTosAccepted = !requiresTos || tosAccepted

            val queuedActionLabel: String? = when (val upload = pendingInboundUpload) {
                is PendingInboundUpload.StagedImage ->
                    stringResource(R.string.inbound_share_login_ready_image, upload.displayName)

                is PendingInboundUpload.StagedImageBatch ->
                    pluralStringResource(
                        R.plurals.inbound_share_login_ready_image_batch,
                        upload.items.size,
                        upload.items.size,
                    )

                PendingInboundUpload.OpenTextureMode ->
                    stringResource(R.string.inbound_share_login_ready_texture_mode)

                is PendingInboundUpload.SharedText ->
                    stringResource(R.string.inbound_share_login_ready_text)

                null -> when (val textShare = pendingInboundTextShare) {
                    null -> when (val shortcut = pendingShortcutAction) {
                        PendingShortcutAction.TeleportHome ->
                            stringResource(R.string.inbound_share_login_ready_home)

                        is PendingShortcutAction.TeleportLandmark ->
                            stringResource(R.string.inbound_share_login_ready_landmark, shortcut.landmarkName)

                        null -> null
                    }

                    else -> if (textShare.directShareTarget != null) {
                        stringResource(R.string.inbound_share_login_ready_direct_chat)
                    } else {
                        stringResource(R.string.inbound_share_login_ready_text_choose)
                    }
                }
            }
            if (queuedActionLabel != null) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = cs.primaryContainer.copy(alpha = 0.2f),
                    contentColor = cs.primary,
                    border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("login_pending_inbound_banner"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = when {
                                pendingInboundUpload != null -> Icons.Filled.Image
                                pendingInboundTextShare != null -> Icons.AutoMirrored.Filled.Chat
                                else -> Icons.Filled.Explore
                            },
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = queuedActionLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        ThemedIconButton(
                            onClick = { host.dismissPendingInboundActions() },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("login_pending_inbound_dismiss"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.inbound_share_login_dismiss_cd),
                                tint = cs.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (autoReconnectState.isActive) {
                val reconnectDetail = when (val st = autoReconnectState) {
                    is AutoReconnectState.WaitingForNetwork ->
                        stringResource(R.string.error_recovery_waiting_network)

                    is AutoReconnectState.Scheduled ->
                        stringResource(R.string.error_recovery_reconnecting_attempt, st.attempt, st.maxAttempts)

                    is AutoReconnectState.Attempting ->
                        stringResource(R.string.error_recovery_reconnecting_attempt, st.attempt, st.maxAttempts)

                    else -> stringResource(R.string.login_auto_reconnecting_title)
                }
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = cs.secondaryContainer.copy(alpha = 0.6f),
                    contentColor = cs.onSecondaryContainer,
                    border = BorderStroke(1.dp, cs.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("login_auto_reconnect_banner"),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.login_auto_reconnecting_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.linkpointHeading(),
                        )
                        app.linkpoint.viewer.ui.components.LinkpointLoadingState(
                            modifier = Modifier.fillMaxWidth(),
                            layout = app.linkpoint.viewer.ui.components.LinkpointLoadingLayout.Inline,
                            size = 16.dp,
                            label = reconnectDetail,
                            contentPadding = PaddingValues(0.dp),
                            labelColor = cs.onSecondaryContainer,
                            action = {
                                ThemedButton(
                                    onClick = { host.cancelLogin() },
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("login_auto_reconnect_cancel"),
                                    variant = ThemedButtonVariant.TEXT,
                                ) {
                                    Text(stringResource(R.string.login_auto_reconnecting_cancel))
                                }
                            },
                        )
                    }
                }
            }

            disconnectNotice?.let { notice ->
                val canReconnect = !working && name.isNotBlank() && (password.isNotEmpty() || passwordOptional) && effectiveTosAccepted
                val reconnectLabel = if (!notice.regionName.isNullOrBlank()) {
                    stringResource(R.string.login_reconnect_region, notice.regionName)
                } else {
                    stringResource(R.string.login_reconnect_generic)
                }
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = cs.errorContainer.copy(alpha = 0.35f),
                    contentColor = cs.onErrorContainer,
                    border = BorderStroke(1.dp, cs.error.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("login_disconnect_banner"),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Top,
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Warning,
                                    contentDescription = null,
                                    tint = cs.error,
                                    modifier = Modifier.size(22.dp),
                                )
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = stringResource(R.string.login_disconnect_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = cs.error,
                                    )
                                    Text(
                                        text = notice.formattedDetail(),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = cs.onSurface,
                                        modifier = Modifier.linkpointAssertiveAlert(),
                                    )
                                }
                            }
                            ThemedIconButton(
                                onClick = { host.dismissDisconnectNotice() },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("login_disconnect_dismiss"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.login_disconnect_dismiss_cd),
                                    tint = cs.onSurfaceVariant,
                                )
                            }
                        }
                        ThemedButton(
                            onClick = {
                                host.login(grid, name, password, rememberMe, "last", mfa, savePassword, effectiveTosAccepted)
                            },
                            enabled = canReconnect,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("login_disconnect_reconnect"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(reconnectLabel)
                        }
                        if (hasRetainedDisconnectChat) {
                            ThemedButton(
                                onClick = { showDisconnectChatSheet = true },
                                variant = ThemedButtonVariant.OUTLINED,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("login_disconnect_view_chat"),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Chat,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.login_disconnect_view_chat))
                            }
                        }
                    }
                }
                if (showDisconnectChatSheet && hasRetainedDisconnectChat) {
                    PostDisconnectChatSheet(
                        host = host,
                        notice = notice,
                        reconnectLabel = reconnectLabel,
                        canReconnect = canReconnect,
                        onDismiss = { showDisconnectChatSheet = false },
                        onReconnect = {
                            host.login(grid, name, password, rememberMe, "last", mfa, savePassword, effectiveTosAccepted)
                        },
                    )
                }
            }

            if (savedAccounts.isNotEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.shell_login_saved_accounts),
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        for (account in savedAccounts) {
                            val selected = LoginSavedAccountRemovalLogic.matchesAccount(
                                gridKey = gridKey,
                                residentName = name,
                                profile = account,
                            )
                            val accGridLabel = Grid.byKey(account.gridKey, customGrids).label
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ThemedHudChip(
                                    label = "${account.residentName} · $accGridLabel",
                                    icon = Icons.Filled.SwitchAccount,
                                    selected = selected,
                                    role = Role.Tab,
                                    onClick = {
                                        if (!working) {
                                            if (!selected) {
                                                host.clearRetainedChat()
                                                showDisconnectChatSheet = false
                                            }
                                            gridKey = account.gridKey
                                            prefs.gridKey = account.gridKey
                                            name = account.residentName
                                            passwordEditedManually = false
                                            biometricUnlockError = null
                                            start = account.startLocation
                                            if (account.startLocation.startsWith("uri:", ignoreCase = true)) {
                                                val accountFavs = LoginStartSelectorLogic.buildFavoriteOptions(
                                                    prefs.loadCachedFavoriteLandmarks(account.gridKey, account.residentName),
                                                )
                                                val accountRecents = LoginStartSelectorLogic.buildRecentOptions(
                                                    prefs.loadRecentTeleportLocations(account.gridKey),
                                                )
                                                val matchedFav = LoginStartSelectorLogic.matchFavorite(account.startLocation, accountFavs)
                                                val matchedRecent = LoginStartSelectorLogic.matchRecent(account.startLocation, accountRecents)
                                                val parsed = SlurlParser.parse(account.startLocation)
                                                selectedDest = matchedFav?.destination ?: matchedRecent?.destination ?: parsed
                                                selectedFavoriteName = matchedFav?.title
                                                customStartMode = matchedFav == null && matchedRecent == null
                                                customStartInput = if (customStartMode) {
                                                    parsed?.toCoordinatePath()
                                                        ?: account.startLocation.removePrefix("uri:").replace('&', '/')
                                                } else {
                                                    ""
                                                }
                                            } else {
                                                customStartMode = false
                                                selectedDest = null
                                                selectedFavoriteName = null
                                                customStartInput = ""
                                            }
                                            val accountKey = "${account.gridKey}|${account.residentName}"
                                            val chipGateDecision = BiometricGatePolicy.evaluateSavedAccountGate(
                                                enabled = biometricAccountUnlockEnabled,
                                                hasSavedCredential = prefs.hasSavedPassword(
                                                    account.gridKey,
                                                    account.residentName,
                                                ),
                                                capability = BiometricGate.capability(context),
                                            )
                                            if (chipGateDecision is GateDecision.RequirePrompt &&
                                                unlockedAccountKey != accountKey
                                            ) {
                                                password = ""
                                                requestSavedAccountUnlock(account.gridKey, account.residentName)
                                            }
                                        }
                                    },
                                    modifier = Modifier.testTag("login_saved_account_${account.gridKey}_${account.residentName}"),
                                )
                                ThemedIconButton(
                                    onClick = { pendingRemoveAccount = account to accGridLabel },
                                    enabled = !working,
                                    colors = IconButtonDefaults.iconButtonColors(
                                        contentColor = cs.onSurfaceVariant,
                                    ),
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("login_remove_account_${account.gridKey}_${account.residentName}"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Delete,
                                        contentDescription = stringResource(
                                            R.string.shell_login_remove_account_cd,
                                            account.residentName,
                                        ),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            ExposedDropdownMenuBox(expanded = menu, onExpandedChange = { menu = it }) {
                ThemedTextField(
                    value = grid.label,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text(stringResource(R.string.shell_login_grid)) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(menu) },
                    modifier = Modifier
                        .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                        .fillMaxWidth()
                        .testTag("login_grid_selector"),
                )
                ExposedDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    for (g in presetGrids) {
                        ThemedDropdownMenuItem(
                            text = { Text(g.label) },
                            onClick = {
                                if (gridKey != g.key && !customStartMode && start.startsWith("uri:", ignoreCase = true)) {
                                    start = "last"
                                    selectedDest = null
                                    selectedFavoriteName = null
                                }
                                gridKey = g.key
                                prefs.gridKey = g.key
                                menu = false
                            },
                        )
                    }
                    if (customGrids.isNotEmpty()) {
                        HorizontalDivider(color = cs.outlineVariant)
                        for (g in customGrids) {
                            ThemedDropdownMenuItem(
                                text = {
                                    Column {
                                        Text(g.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            if (g.kind == DestinationKind.LINKPOINT_WORLD) {
                                                stringResource(R.string.shell_login_world_seed, g.worldSeed)
                                            } else {
                                                g.loginUrl
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                },
                                trailingIcon = {
                                    ThemedIconButton(
                                        onClick = {
                                            host.deleteCustomGrid(g.key)
                                            if (gridKey == g.key) {
                                                gridKey = Grid.AGNI.key
                                                selectedDest = null
                                                selectedFavoriteName = null
                                                if (start.startsWith("uri:", ignoreCase = true)) start = "last"
                                            }
                                        },
                                        modifier = Modifier.size(48.dp).testTag("login_delete_grid_${g.key}"),
                                    ) {
                                        Icon(
                                            Icons.Filled.Delete,
                                            contentDescription = stringResource(R.string.shell_login_delete_grid_cd, g.label),
                                            tint = cs.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                },
                                onClick = {
                                    if (gridKey != g.key && !customStartMode && start.startsWith("uri:", ignoreCase = true)) {
                                        start = "last"
                                        selectedDest = null
                                        selectedFavoriteName = null
                                    }
                                    gridKey = g.key
                                    prefs.gridKey = g.key
                                    menu = false
                                },
                                modifier = Modifier.testTag("login_custom_grid_${g.key}"),
                            )
                        }
                    }
                    HorizontalDivider(color = cs.outlineVariant)
                    ThemedDropdownMenuItem(
                        leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null) },
                        text = { Text(stringResource(R.string.shell_login_add_custom_grid)) },
                        onClick = {
                            menu = false
                            showAddGridDialog = true
                        },
                        modifier = Modifier.testTag("login_add_custom_grid"),
                    )
                }
            }
            if (grid.kind == DestinationKind.LINKPOINT_WORLD) {
                // Manifold world: display name + Enter. No password, MFA,
                // splash or ToS — those are SL-login-only, and federated
                // identity/cache stay segregated from SL credentials/cache.
                ThemedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.shell_login_world_display_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("world_display_name_input"),
                )
                Text(
                    stringResource(R.string.shell_login_world_offline_planet_desc, grid.worldSeed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                )
                ThemedButton(
                    onClick = { host.enterWorld(grid, name) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("world_enter_button"),
                ) {
                    Text(stringResource(R.string.shell_login_world_enter))
                }
            } else {
                val needsMfa = ui as? LoginUi.NeedsMfa
                val showMfaField = LoginMfaUiLogic.shouldShowMfaField(ui, grid.key, mfa)
                val submitBlocker = LoginMfaUiLogic.submitBlockerReason(
                    ui = ui,
                    gridLabel = grid.label,
                    name = name,
                    password = password,
                    tosAccepted = tosAccepted,
                    customStartMode = customStartMode,
                    hasSelectedDestination = selectedDest != null,
                    mfaInput = mfa,
                    requiresTos = requiresTos,
                    passwordOptional = passwordOptional,
                )
                val canSubmit = submitBlocker == null
                val submitLogin = {
                    host.login(grid, name, password, rememberMe, start, mfa, savePassword, effectiveTosAccepted)
                }
                ThemedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.shell_login_avatar_name)) },
                    singleLine = true,
                    keyboardOptions = LoginCredentialInputDefaults.usernameKeyboardOptions,
                    keyboardActions = KeyboardActions(
                        onNext = { focusManager.moveFocus(FocusDirection.Next) },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .linkpointAutofill(ContentType.Username)
                        .testTag("login_name_input"),
                    enabled = !working,
                )
                ThemedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        passwordEditedManually = true
                    },
                    label = {
                        Text(
                            stringResource(
                                if (passwordOptional) R.string.shell_login_password_optional else R.string.shell_login_password,
                            ),
                        )
                    },
                    singleLine = true,
                    enabled = !working,
                    visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = LoginCredentialInputDefaults.passwordKeyboardOptions(showMfaField),
                    keyboardActions = KeyboardActions(
                        onNext = { focusManager.moveFocus(FocusDirection.Next) },
                        onDone = {
                            if (canSubmit) submitLogin()
                        },
                    ),
                    trailingIcon = {
                        ThemedIconButton(
                            onClick = { passwordVisible = !passwordVisible },
                            modifier = Modifier.testTag("login_password_visibility_button"),
                        ) {
                            Icon(
                                imageVector = if (passwordVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = stringResource(
                                    if (passwordVisible) {
                                        R.string.shell_login_hide_password_cd
                                    } else {
                                        R.string.shell_login_show_password_cd
                                    },
                                ),
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .linkpointAutofill(ContentType.Password)
                        .testTag("login_password_input"),
                )
                val savedPasswordLocked =
                    hasSavedPasswordForAccount &&
                        password.isEmpty() &&
                        unlockedAccountKey != "$gridKey|$name" &&
                        BiometricGatePolicy.evaluateSavedAccountGate(
                            enabled = biometricAccountUnlockEnabled,
                            hasSavedCredential = true,
                            capability = BiometricGate.capability(context),
                        ) is GateDecision.RequirePrompt
                if (savedPasswordLocked) {
                    ThemedButton(
                        onClick = { requestSavedAccountUnlock(gridKey, name) },
                        enabled = !working,
                        variant = ThemedButtonVariant.TONAL,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("login_unlock_saved_password_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Fingerprint,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.shell_login_unlock_saved_password))
                    }
                }
                biometricUnlockError?.let { errText ->
                    Text(
                        text = errText,
                        color = cs.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .linkpointPoliteStatus()
                            .testTag("login_biometric_unlock_error"),
                    )
                }
                if (needsMfa != null) {
                    Text(
                        text = needsMfa.message,
                        color = if (needsMfa.rejectedCode) cs.error else cs.tertiary,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .linkpointPoliteStatus()
                            .testTag("login_mfa_status"),
                    )
                }
                if (showMfaField) {
                    val mfaError = if (needsMfa?.rejectedCode == true && LoginClient.sanitizeMfaToken(mfa).isEmpty()) {
                        stringResource(R.string.shell_login_mfa_wait_next_code)
                    } else {
                        null
                    }
                    ThemedTextField(
                        value = mfa,
                        onValueChange = { raw ->
                            // Accept digits and optional backup-code characters; strip spaces/dashes cleanly.
                            mfa = LoginMfaUiLogic.filterMfaInput(raw)
                        },
                        label = {
                            Text(
                                stringResource(
                                    if (needsMfa != null) {
                                        R.string.shell_login_mfa_required_label
                                    } else {
                                        R.string.shell_login_mfa_optional_label
                                    },
                                ),
                            )
                        },
                        placeholder = { Text(stringResource(R.string.shell_login_6_digit_code_from_authenticator)) },
                        supportingText = {
                            Text(
                                mfaError ?: stringResource(R.string.shell_login_mfa_leave_blank_hint),
                            )
                        },
                        singleLine = true,
                        enabled = !working,
                        isError = mfaError != null,
                        keyboardOptions = LoginCredentialInputDefaults.mfaKeyboardOptions,
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (canSubmit) submitLogin()
                            },
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .linkpointAutofill(ContentType.SmsOtpCode)
                            .linkpointFieldError(mfaError)
                            .testTag("login_mfa_input"),
                    )
                }
                val startLabel = LoginStartSelectorLogic.resolveStartLabel(
                    start = start,
                    customStartMode = customStartMode,
                    selectedDest = selectedDest,
                    selectedFavoriteName = selectedFavoriteName,
                    favorites = favoriteOptions,
                    recents = recentOptions,
                )
                val startSelectionKind = LoginStartSelectorLogic.resolveSelectionKind(
                    start = start,
                    customStartMode = customStartMode,
                    selectedFavoriteName = selectedFavoriteName,
                    favorites = favoriteOptions,
                    recents = recentOptions,
                )
                val normalizedCurrentStartUri = LoginStartSelectorLogic.normalizedUriOrNull(start)
                val startLeadingIcon = when (startSelectionKind) {
                    StartSelectionKind.LAST -> Icons.Filled.History
                    StartSelectionKind.HOME -> Icons.Filled.Home
                    StartSelectionKind.FAVORITE -> Icons.Filled.Star
                    StartSelectionKind.RECENT -> Icons.Filled.Schedule
                    StartSelectionKind.CUSTOM -> Icons.Filled.Explore
                }
                val startLeadingTint = when (startSelectionKind) {
                    StartSelectionKind.FAVORITE, StartSelectionKind.CUSTOM -> cs.primary
                    else -> cs.onSurfaceVariant
                }
                ExposedDropdownMenuBox(expanded = startMenu, onExpandedChange = { startMenu = it }) {
                    ThemedTextField(
                        value = startLabel,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.shell_login_start_at)) },
                        leadingIcon = {
                            Icon(
                                imageVector = startLeadingIcon,
                                contentDescription = null,
                                tint = startLeadingTint,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(startMenu) },
                        modifier = Modifier
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth()
                            .testTag("login_start_selector"),
                    )
                    ExposedDropdownMenu(expanded = startMenu, onDismissRequest = { startMenu = false }) {
                        val isLastSelected = startSelectionKind == StartSelectionKind.LAST
                        ThemedDropdownMenuItem(
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.History,
                                    contentDescription = null,
                                    tint = if (isLastSelected) cs.primary else cs.onSurfaceVariant,
                                )
                            },
                            text = {
                                Text(
                                    text = stringResource(R.string.shell_login_last_location),
                                    color = if (isLastSelected) cs.primary else cs.onSurface,
                                )
                            },
                            trailingIcon = if (isLastSelected) {
                                {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = null,
                                        tint = cs.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            } else {
                                null
                            },
                            onClick = {
                                customStartMode = false
                                selectedDest = null
                                selectedFavoriteName = null
                                start = "last"
                                startMenu = false
                            },
                            modifier = Modifier
                                .background(if (isLastSelected) cs.primaryContainer.copy(alpha = 0.15f) else Color.Transparent)
                                .testTag("login_start_option_last"),
                        )
                        val isHomeSelected = startSelectionKind == StartSelectionKind.HOME
                        ThemedDropdownMenuItem(
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Home,
                                    contentDescription = null,
                                    tint = if (isHomeSelected) cs.primary else cs.onSurfaceVariant,
                                )
                            },
                            text = {
                                Text(
                                    text = stringResource(R.string.shell_login_home),
                                    color = if (isHomeSelected) cs.primary else cs.onSurface,
                                )
                            },
                            trailingIcon = if (isHomeSelected) {
                                {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = null,
                                        tint = cs.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            } else {
                                null
                            },
                            onClick = {
                                customStartMode = false
                                selectedDest = null
                                selectedFavoriteName = null
                                start = "home"
                                startMenu = false
                            },
                            modifier = Modifier
                                .background(if (isHomeSelected) cs.primaryContainer.copy(alpha = 0.15f) else Color.Transparent)
                                .testTag("login_start_option_home"),
                        )
                        if (favoriteOptions.isNotEmpty()) {
                            HorizontalDivider(color = cs.outlineVariant)
                            Text(
                                text = stringResource(R.string.shell_login_start_favorites).uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(horizontal = 16.dp, vertical = 6.dp)
                                    .testTag("login_start_section_favorites"),
                            )
                            favoriteOptions.forEachIndexed { index, fav ->
                                val isSelected = !customStartMode &&
                                    normalizedCurrentStartUri != null &&
                                    fav.startUri.equals(normalizedCurrentStartUri, ignoreCase = true) &&
                                    (selectedFavoriteName == null || selectedFavoriteName == fav.title)
                                ThemedDropdownMenuItem(
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Filled.Star,
                                            contentDescription = null,
                                            tint = if (isSelected) cs.primary else cs.tertiary,
                                        )
                                    },
                                    text = {
                                        Column {
                                            Text(
                                                text = fav.title,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                                                color = if (isSelected) cs.primary else cs.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = fav.subtitle,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (isSelected) cs.primary.copy(alpha = 0.8f) else cs.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    },
                                    trailingIcon = if (isSelected) {
                                        {
                                            Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = null,
                                                tint = cs.primary,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        customStartMode = false
                                        selectedDest = fav.destination
                                        selectedFavoriteName = fav.title
                                        start = fav.startUri
                                        startMenu = false
                                    },
                                    modifier = Modifier
                                        .background(if (isSelected) cs.primaryContainer.copy(alpha = 0.15f) else Color.Transparent)
                                        .testTag("login_start_favorite_$index"),
                                )
                            }
                        }
                        if (recentOptions.isNotEmpty()) {
                            HorizontalDivider(color = cs.outlineVariant)
                            Text(
                                text = stringResource(R.string.shell_login_start_recent_locations).uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(horizontal = 16.dp, vertical = 6.dp)
                                    .testTag("login_start_section_recent"),
                            )
                            recentOptions.forEachIndexed { index, recent ->
                                val isSelected = !customStartMode &&
                                    selectedFavoriteName == null &&
                                    normalizedCurrentStartUri != null &&
                                    recent.startUri.equals(normalizedCurrentStartUri, ignoreCase = true)
                                ThemedDropdownMenuItem(
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Filled.Schedule,
                                            contentDescription = null,
                                            tint = if (isSelected) cs.primary else cs.onSurfaceVariant,
                                        )
                                    },
                                    text = {
                                        Column {
                                            Text(
                                                text = recent.title,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                                                color = if (isSelected) cs.primary else cs.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = recent.subtitle,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (isSelected) cs.primary.copy(alpha = 0.8f) else cs.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    },
                                    trailingIcon = if (isSelected) {
                                        {
                                            Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = null,
                                                tint = cs.primary,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        customStartMode = false
                                        selectedDest = recent.destination
                                        selectedFavoriteName = null
                                        start = recent.startUri
                                        startMenu = false
                                    },
                                    modifier = Modifier
                                        .background(if (isSelected) cs.primaryContainer.copy(alpha = 0.15f) else Color.Transparent)
                                        .testTag("login_start_recent_$index"),
                                )
                            }
                        }
                        HorizontalDivider(color = cs.outlineVariant)
                        ThemedDropdownMenuItem(
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Explore,
                                    contentDescription = null,
                                    tint = cs.primary,
                                )
                            },
                            text = {
                                Text(
                                    text = stringResource(R.string.shell_login_custom_region_or_slurl),
                                    color = cs.primary,
                                )
                            },
                            onClick = {
                                customStartMode = true
                                selectedFavoriteName = null
                                val parsed = SlurlParser.parse(customStartInput)
                                selectedDest = parsed
                                if (parsed != null) {
                                    start = parsed.toStartLocationUri()
                                    SlurlParser.resolveGridKey(parsed.gridHost, customGrids)?.let { gridKey = it }
                                }
                                startMenu = false
                            },
                            modifier = Modifier.testTag("login_start_option_custom"),
                        )
                    }
                }
                var pendingScannedLocalRegion by remember { mutableStateOf<PairingPayload.LocalRegion?>(null) }
                var qrScanNotice by remember { mutableStateOf<String?>(null) }

                val launchLoginQrScanner = rememberQrScannerLauncher(
                    onPayloadScanned = { payload ->
                        qrScanNotice = null
                        when (payload) {
                            is PairingPayload.Slurl -> {
                                val dest = payload.destination ?: SlurlParser.parseUrl(payload.rawUrl)
                                customStartMode = true
                                selectedFavoriteName = null
                                customStartInput = dest?.toCoordinatePath() ?: payload.rawUrl
                                selectedDest = dest
                                if (dest != null) {
                                    start = dest.toStartLocationUri()
                                    SlurlParser.resolveGridKey(dest.gridHost, customGrids)?.let { gridKey = it }
                                    qrScanNotice = "Destination set: ${dest.toDisplayLabel()}"
                                }
                            }

                            is PairingPayload.LocalRegion -> {
                                pendingScannedLocalRegion = payload
                            }

                            is PairingPayload.McpClient -> {
                                qrScanNotice = "MCP QR codes are scanned by your external AI client."
                            }
                        }
                    },
                    onScanError = { message ->
                        qrScanNotice = message
                    },
                )

                if (pendingScannedLocalRegion != null) {
                    val scanned = pendingScannedLocalRegion!!
                    ScannedLocalRegionConfirmDialog(
                        payload = scanned,
                        onConfirm = {
                            scannedCustomGridUri = scanned.loginUrl
                            scannedCustomGridLabel = scanned.label ?: "Local Region"
                            password = scanned.inviteCode
                            passwordEditedManually = true
                            pendingScannedLocalRegion = null
                            showAddGridDialog = true
                        },
                        onDismiss = { pendingScannedLocalRegion = null },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ThemedButton(
                        onClick = launchLoginQrScanner,
                        enabled = !working,
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("login_scan_qr_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.QrCodeScanner,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.qr_action_scan))
                    }
                    qrScanNotice?.let { notice ->
                        Text(
                            text = notice,
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.primary,
                            modifier = Modifier
                                .weight(1f)
                                .linkpointPoliteStatus(notice)
                                .testTag("login_qr_scan_notice"),
                        )
                    }
                }
                if (customStartMode) {
                    val customStartError = if (customStartInput.isNotBlank() && selectedDest == null) {
                        stringResource(R.string.shell_login_enter_a_valid_region_name)
                    } else {
                        null
                    }
                    ThemedTextField(
                        value = customStartInput,
                        onValueChange = { raw ->
                            customStartInput = raw
                            val parsed = SlurlParser.parse(raw)
                            selectedDest = parsed
                            if (parsed != null) {
                                start = parsed.toStartLocationUri()
                                SlurlParser.resolveGridKey(parsed.gridHost, customGrids)?.let { gridKey = it }
                            }
                        },
                        label = { Text(stringResource(R.string.shell_login_region_region_x_y_z)) },
                        placeholder = { Text(stringResource(R.string.shell_login_ahern_128_128_30_or)) },
                        singleLine = true,
                        enabled = !working,
                        isError = customStartError != null,
                        supportingText = {
                            when {
                                customStartError != null ->
                                    Text(customStartError)

                                selectedDest != null ->
                                    Text(stringResource(R.string.shell_login_destination, selectedDest!!.toDisplayLabel()))
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .linkpointFieldError(customStartError)
                            .testTag("login_custom_start_input"),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    ThemedCheckboxRow(
                        title = stringResource(R.string.shell_login_remember_name),
                        checked = rememberMe,
                        onCheckedChange = { checked ->
                            rememberMe = checked
                            if (!checked) savePassword = false
                        },
                        enabled = !working,
                        modifier = Modifier.testTag("login_remember_name_checkbox"),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThemedCheckboxRow(
                            title = stringResource(R.string.shell_login_save_password_encrypted),
                            checked = savePassword,
                            onCheckedChange = { checked ->
                                savePassword = checked
                                if (checked) rememberMe = true
                            },
                            enabled = !working,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("login_save_password_checkbox"),
                        )
                        if (hasSavedPasswordForAccount) {
                            ThemedButton(
                                onClick = {
                                    host.clearSavedPasswordFor(grid.key, name)
                                    host.clearLoginFormDraft()
                                    hasSavedPasswordForAccount = false
                                    unlockedAccountKey = null
                                    biometricUnlockError = null
                                    password = ""
                                    passwordEditedManually = false
                                },
                                enabled = !working,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("login_clear_saved_password_button"),
                                variant = ThemedButtonVariant.TEXT,
                            ) {
                                Text(stringResource(R.string.shell_login_clear_saved))
                            }
                        }
                    }
                }
                if (requiresTos) {
                    // Terms of Service presentation + explicit acceptance (TPV compliance).
                    // Login stays blocked until the user accepts THIS grid's terms; acceptance
                    // is persisted per grid and is the only source of the agree_to_tos assertion.
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (grid.termsUrl.isNotBlank()) {
                            ThemedButton(
                                onClick = { val _ = runCatching { uriHandler.openUri(grid.termsUrl) } },
                                enabled = !working,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("login_tos_link"),
                                variant = ThemedButtonVariant.TEXT,
                            ) {
                                Text(stringResource(R.string.shell_login_read_the_terms_of_service, grid.label))
                            }
                        } else {
                            Text(
                                stringResource(R.string.shell_login_before_logging_in_read_the, grid.label),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        ThemedCheckboxRow(
                            title = stringResource(R.string.shell_login_agree_tos_checkbox),
                            checked = tosAccepted,
                            onCheckedChange = { checked ->
                                tosAccepted = checked
                                prefs.setTosAccepted(grid.key, checked)
                            },
                            enabled = !working,
                            modifier = Modifier.testTag("login_tos_checkbox"),
                        )
                    }
                } else {
                    val (localStatusText, localStatusIsError) = when (val st = localGridStatus) {
                        LocalGridStatus.Stopped ->
                            stringResource(R.string.shell_login_local_sim_stopped) to false

                        LocalGridStatus.Starting ->
                            stringResource(R.string.shell_login_local_sim_starting) to false

                        is LocalGridStatus.Hosting ->
                            stringResource(
                                if (st.shareable) {
                                    R.string.shell_login_local_sim_running_lan
                                } else {
                                    R.string.shell_login_local_sim_running_local
                                },
                            ) to false

                        is LocalGridStatus.Failed ->
                            stringResource(R.string.shell_login_local_sim_failed, st.message) to true
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp)
                            .linkpointPoliteStatus(localStatusText, mergeDescendants = true)
                            .testTag("login_local_grid_status"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        when {
                            localGridStatus is LocalGridStatus.Starting ->
                                CrystalLoader(modifier = Modifier.size(16.dp), variant = CrystalLoaderVariant.Inline)

                            localStatusIsError ->
                                Icon(
                                    imageVector = Icons.Filled.Warning,
                                    contentDescription = null,
                                    tint = cs.error,
                                    modifier = Modifier.size(16.dp),
                                )

                            else ->
                                Icon(
                                    imageVector = Icons.Filled.Info,
                                    contentDescription = null,
                                    tint = cs.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                        }
                        Text(
                            text = localStatusText,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (localStatusIsError) cs.error else cs.onSurfaceVariant,
                        )
                    }
                }
                val registerUrl = remember(grid) { LoginRecoveryUiLogic.registerUrl(grid) }
                val passwordUrl = remember(grid) { LoginRecoveryUiLogic.passwordUrl(grid) }
                val helpUrl = remember(grid) { LoginRecoveryUiLogic.helpUrl(grid) }
                when (val u = ui) {
                    is LoginUi.Failed -> {
                        val showResetInError = LoginRecoveryUiLogic.shouldShowResetPassword(u, grid)
                        val showHelpInError = LoginRecoveryUiLogic.shouldShowHelpInError(u, grid)
                        Surface(
                            shape = LocalLinkpointLook.current.cardShape,
                            color = cs.errorContainer.copy(alpha = 0.35f),
                            contentColor = cs.onErrorContainer,
                            border = BorderStroke(1.dp, cs.error.copy(alpha = 0.4f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .linkpointAssertiveAlert()
                                .testTag("login_error_alert"),
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Warning,
                                        contentDescription = null,
                                        tint = cs.error,
                                        modifier = Modifier
                                            .padding(top = 2.dp)
                                            .size(20.dp),
                                    )
                                    Text(
                                        text = u.message,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = cs.onErrorContainer,
                                    )
                                }
                                if (showResetInError || showHelpInError) {
                                    FlowRow(
                                        modifier = Modifier.padding(start = 26.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        if (showResetInError && passwordUrl != null) {
                                            ThemedButton(
                                                onClick = { val _ = runCatching { uriHandler.openUri(passwordUrl) } },
                                                enabled = !working,
                                                colors = ButtonDefaults.textButtonColors(contentColor = cs.error),
                                                modifier = Modifier
                                                    .defaultMinSize(minHeight = 48.dp)
                                                    .testTag("login_reset_password_button"),
                                                variant = ThemedButtonVariant.TEXT,
                                            ) {
                                                Text(stringResource(R.string.shell_login_reset_password))
                                            }
                                        }
                                        if (showHelpInError && helpUrl != null) {
                                            ThemedButton(
                                                onClick = { val _ = runCatching { uriHandler.openUri(helpUrl) } },
                                                enabled = !working,
                                                colors = ButtonDefaults.textButtonColors(contentColor = cs.error),
                                                modifier = Modifier
                                                    .defaultMinSize(minHeight = 48.dp)
                                                    .testTag("login_error_help_button"),
                                                variant = ThemedButtonVariant.TEXT,
                                            ) {
                                                Text(stringResource(R.string.shell_login_need_help_logging_in))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    else -> Unit
                }
                if (working) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ThemedButton(
                            onClick = {},
                            enabled = false,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("login_submit_button"),
                        ) {
                            val connectingLabel = stringResource(R.string.shell_login_connecting)
                            LinkpointLoadingState(
                                layout = LinkpointLoadingLayout.Inline,
                                size = 18.dp,
                                label = if (layout.uppercaseHeaders) connectingLabel.uppercase() else connectingLabel,
                                contentPadding = PaddingValues(0.dp),
                                labelColor = LocalContentColor.current,
                            )
                        }
                        ThemedButton(
                            onClick = { host.cancelLogin() },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("login_cancel_button"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            val cancelLabel = stringResource(R.string.action_cancel)
                            Text(if (layout.uppercaseHeaders) cancelLabel.uppercase() else cancelLabel)
                        }
                    }
                } else {
                    ThemedButton(
                        onClick = submitLogin,
                        enabled = canSubmit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("login_submit_button"),
                    ) {
                        val rawSubmitLabel = stringResource(
                            if (needsMfa != null) R.string.shell_login_verify_and_log_in else R.string.shell_login_log_in,
                        )
                        Text(if (layout.uppercaseHeaders) rawSubmitLabel.uppercase() else rawSubmitLabel)
                    }
                    submitBlocker?.let { blocker ->
                        val blockerText = if (blocker.formatArg != null) {
                            stringResource(blocker.messageRes, blocker.formatArg)
                        } else {
                            stringResource(blocker.messageRes)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 2.dp)
                                .linkpointPoliteStatus(blockerText, mergeDescendants = true)
                                .testTag("login_submit_blocker_reason"),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Info,
                                contentDescription = null,
                                tint = cs.primary,
                                modifier = Modifier
                                    .padding(top = 1.dp)
                                    .size(16.dp),
                            )
                            Text(
                                text = blockerText,
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (hasOfflineData) {
                    ThemedButton(
                        onClick = { startupOverlay = StartupOverlay.OFFLINE_HUB },
                        enabled = !working,
                        variant = ThemedButtonVariant.TONAL,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("login_browse_offline_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CloudOff,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.shell_login_browse_offline))
                    }
                }
                if (registerUrl != null || helpUrl != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (registerUrl != null) {
                            ThemedButton(
                                onClick = { val _ = runCatching { uriHandler.openUri(registerUrl) } },
                                enabled = !working,
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("login_create_account_button"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Text(
                                    text = stringResource(R.string.shell_login_create_account),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (helpUrl != null) {
                            ThemedButton(
                                onClick = { val _ = runCatching { uriHandler.openUri(helpUrl) } },
                                enabled = !working,
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("login_help_button"),
                                variant = ThemedButtonVariant.TEXT,
                            ) {
                                Text(
                                    text = stringResource(R.string.shell_login_need_help_logging_in),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                Text(
                    stringResource(
                        if (savePassword) {
                            R.string.shell_login_password_saved_disclosure
                        } else {
                            R.string.shell_login_password_not_saved_disclosure
                        },
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.shell_login_linkpoint_is_an_open_source),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.testTag("login_linden_disclosure"),
                )
            }
        }

        val look = LocalLinkpointLook.current
        val glassEnabled = LocalGlassEffectsEnabled.current
        when (look.look.card) {
            CardStyle.FLAT -> {
                Column(
                    modifier = containerMod.padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    content = formContent,
                )
            }

            CardStyle.RULE -> {
                Row(modifier = containerMod.height(IntrinsicSize.Min)) {
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .fillMaxHeight()
                            .background(cs.primary),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        content = formContent,
                    )
                }
            }

            CardStyle.FROSTED -> {
                if (glassEnabled) {
                    Box(
                        modifier = containerMod.themedLiquidGlass(
                            cornerRadius = 28.dp,
                            alpha = 0.84f,
                            refractionStrength = 1.0f,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(22.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            content = formContent,
                        )
                    }
                } else {
                    Surface(
                        modifier = containerMod,
                        shape = look.cardShape,
                        color = look.cardSurface.copy(alpha = 1f),
                        contentColor = look.cardContentColor,
                        border = look.cardBorder,
                        shadowElevation = look.cardElevation,
                    ) {
                        Column(
                            modifier = Modifier.padding(22.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            content = formContent,
                        )
                    }
                }
            }

            CardStyle.GLOSS -> {
                val glossMod = if (glassEnabled) {
                    containerMod.frutigerAeroGloss(cornerRadius = 16.dp, tint = cs.surfaceContainerHigh)
                } else {
                    containerMod
                }
                Surface(
                    modifier = glossMod,
                    shape = look.cardShape,
                    color = if (glassEnabled) Color.Transparent else look.cardSurface,
                    contentColor = look.cardContentColor,
                    border = if (glassEnabled) null else look.cardBorder,
                    shadowElevation = look.cardElevation,
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        content = formContent,
                    )
                }
            }

            CardStyle.BEVEL -> {
                Surface(
                    modifier = containerMod,
                    shape = look.cardShape,
                    color = look.cardSurface,
                    contentColor = look.cardContentColor,
                    border = look.cardBorder,
                    shadowElevation = look.cardElevation,
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        content = formContent,
                    )
                }
            }

            CardStyle.BOX, CardStyle.SOFT, CardStyle.QUIET, CardStyle.CAP, CardStyle.TONAL, CardStyle.CHAMFER -> {
                val decoratedMod = when (layout.navChrome) {
                    NavChrome.WINAMP_CLASSIC, NavChrome.WIN95_CLASSIC -> containerMod.bevel3DFrame(raised = true, thickness = 2.dp)
                    else -> containerMod
                }
                val isBeveled = layout.navChrome == NavChrome.WINAMP_CLASSIC || layout.navChrome == NavChrome.WIN95_CLASSIC
                Surface(
                    modifier = decoratedMod,
                    shape = look.cardShape,
                    color = look.cardSurface,
                    contentColor = look.cardContentColor,
                    border = if (isBeveled) null else look.cardBorder,
                    shadowElevation = look.cardElevation,
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        content = formContent,
                    )
                }
            }
        }
    }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
            .safeAreaChromePadding()
            .imePadding(),
    ) {
        if (layout.navChrome == NavChrome.PSP_XMB) {
            XmbSilkWaveBackdrop(modifier = Modifier.fillMaxSize())
        }
        val wideLayout = maxWidth >= 860.dp
        val effectiveScale = effectiveFontScale(LocalDensity.current.fontScale, LocalLargeTypeEnabled.current)
        val wrapTopBar = effectiveScale >= 1.3f || maxWidth < 480.dp
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Startup top bar: Master audio mute first (WCAG 1.4.2 / G170) + Sound mixer + Appearance + Settings.
            // Measure fixed chips at their natural single-line width first; let the longer
            // layout/palette chip absorb remaining space (or wrap cleanly via FlowRow on narrow screens / large font scales).
            val audioSettings by host.audioSettings.collectAsState()
            val topBarModifier = Modifier
                .fillMaxWidth()
                .widthIn(max = if (wideLayout) 1100.dp else 540.dp)
            val masterMuteButton: @Composable () -> Unit = {
                MasterAudioMuteButton(
                    muted = audioSettings.masterMuted,
                    onToggle = host::toggleMasterMute,
                    modifier = Modifier.testTag("login_master_mute_button"),
                )
            }
            val configuration = LocalConfiguration.current
            val systemLocale = remember(context, configuration) {
                AppLocaleController.resolveSystemLocale(context)
            }
            val activeLanguage = remember(appLanguageTag, systemLocale) {
                AppLanguages.resolveActive(appLanguageTag, systemLocale)
            }
            val languagePillCode = remember(appLanguageTag, systemLocale) {
                AppLanguages.pillCode(appLanguageTag, systemLocale)
            }
            val languageButtonCd = stringResource(R.string.shell_login_language_cd, activeLanguage.nativeName)
            val languageButton: @Composable () -> Unit = {
                ThemedButton(
                    onClick = { showLanguagePicker = true },
                    variant = ThemedButtonVariant.OUTLINED,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics { contentDescription = languageButtonCd }
                        .testTag("login_language_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Language,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = languagePillCode,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            val soundButton: @Composable () -> Unit = {
                ThemedButton(
                    onClick = { startupOverlay = StartupOverlay.SOUND },
                    variant = ThemedButtonVariant.OUTLINED,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("login_sound_button"),
                ) {
                    Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.shell_login_sound),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            val appearanceButton: @Composable (Modifier) -> Unit = { btnMod ->
                ThemedButton(
                    onClick = { showAppearance = true },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = btnMod
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("login_appearance_button"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Icon(Icons.Filled.Palette, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "${LayoutPacks.byKey(layoutKey).name} · ${Palettes.byKey(paletteKey).name}",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            val settingsButton: @Composable () -> Unit = {
                ThemedButton(
                    onClick = { startupOverlay = StartupOverlay.SETTINGS },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("login_settings_button"),
                    variant = ThemedButtonVariant.TONAL,
                ) {
                    Icon(Icons.Filled.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.shell_login_settings),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            if (wrapTopBar) {
                FlowRow(
                    modifier = topBarModifier,
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    masterMuteButton()
                    languageButton()
                    soundButton()
                    appearanceButton(Modifier)
                    settingsButton()
                }
            } else {
                Row(
                    modifier = topBarModifier,
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    masterMuteButton()
                    languageButton()
                    soundButton()
                    appearanceButton(Modifier.weight(1f, fill = false))
                    settingsButton()
                }
            }

            Spacer(Modifier.height(12.dp))

            PostCrashLoginBanner(
                host = host,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = if (wideLayout) 1100.dp else 520.dp)
                    .padding(bottom = 12.dp),
            )

            val supportsGridSplash = grid.kind != DestinationKind.LINKPOINT_WORLD
            LaunchedEffect(supportsGridSplash) {
                if (!supportsGridSplash) {
                    compactPane = CompactLoginPane.SIGN_IN
                }
            }

            if (wideLayout) {
                if (supportsGridSplash) {
                    Row(
                        modifier = Modifier.fillMaxWidth().widthIn(max = 1100.dp),
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        loginFormCard(Modifier.weight(0.95f))
                        GridSplashPanel(
                            host = host,
                            grid = grid,
                            selectedDestination = selectedDest,
                            onSelectDestination = { dest ->
                                selectedDest = dest
                                customStartMode = true
                                customStartInput = dest.toCoordinatePath()
                                start = dest.toStartLocationUri()
                            },
                            onClearDestination = {
                                selectedDest = null
                                customStartMode = false
                                customStartInput = ""
                                start = "last"
                            },
                            modifier = Modifier.weight(1.05f),
                        )
                    }
                } else {
                    loginFormCard(Modifier.fillMaxWidth().widthIn(max = 520.dp))
                }
            } else if (!supportsGridSplash) {
                loginFormCard(Modifier.fillMaxWidth().widthIn(max = 520.dp))
            } else {
                // Compact phones: clean switch between Sign In and live Grid Splash / Destinations
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 520.dp)
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedHudChip(
                        label = stringResource(R.string.shell_login_tab_sign_in),
                        icon = Icons.AutoMirrored.Filled.Login,
                        selected = compactPane == CompactLoginPane.SIGN_IN,
                        role = Role.Tab,
                        onClick = { compactPane = CompactLoginPane.SIGN_IN },
                        modifier = Modifier.weight(1f).testTag("login_pane_signin"),
                    )
                    ThemedHudChip(
                        label = stringResource(R.string.shell_login_tab_splash_destinations),
                        icon = Icons.Filled.Explore,
                        selected = compactPane == CompactLoginPane.SPLASH,
                        role = Role.Tab,
                        accent = cs.secondary,
                        onClick = { compactPane = CompactLoginPane.SPLASH },
                        modifier = Modifier.weight(1f).testTag("login_pane_splash"),
                    )
                }
                Spacer(Modifier.height(10.dp))

                if (compactPane == CompactLoginPane.SIGN_IN) {
                    loginFormCard(Modifier.fillMaxWidth().widthIn(max = 520.dp))
                } else {
                    GridSplashPanel(
                        host = host,
                        grid = grid,
                        selectedDestination = selectedDest,
                        onSelectDestination = { dest ->
                            selectedDest = dest
                            customStartMode = true
                            customStartInput = dest.toCoordinatePath()
                            start = dest.toStartLocationUri()
                            compactPane = CompactLoginPane.SIGN_IN
                        },
                        onClearDestination = {
                            selectedDest = null
                            customStartMode = false
                            customStartInput = ""
                            start = "last"
                        },
                        modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp),
                    )
                }
            }

            val savedCrashCount = savedReports.count {
                it.severity == BugReportSeverity.FATAL_CRASH || it.severity == BugReportSeverity.NATIVE_OR_ANR
            }
            if (savedCrashCount > 0) {
                val bugReportCd = stringResource(R.string.shell_login_send_bug_report_cd)
                Spacer(Modifier.height(12.dp))
                ThemedButton(
                    onClick = {
                        openedDiagnosticsDirectly = true
                        startupOverlay = StartupOverlay.DIAGNOSTICS
                    },
                    modifier = Modifier
                        .widthIn(min = 200.dp, max = 520.dp)
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics { contentDescription = bugReportCd }
                        .testTag("login_send_bug_report_button"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Icon(Icons.Filled.BugReport, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = pluralStringResource(
                            R.plurals.shell_login_send_bug_report_saved,
                            savedCrashCount,
                            savedCrashCount,
                        ),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
        if (layout.navChrome == NavChrome.PIP_BOY) {
            CrtScanlineOverlay(enabled = crtEnabled)
        }
    }

    if (
        LoginCrashPromptLogic.shouldShowPostCrashPopup(
            pendingCrash = pendingCrash,
            isLoginWorking = working,
            isOverlayOpen = startupOverlay != StartupOverlay.NONE,
        )
    ) {
        CrashDetectedDialog(host = host, reportOverride = pendingCrash)
    }

    if (showAppearance) {
        AppearanceBottomSheet(host = host, onDismiss = { showAppearance = false })
    }

    if (showLanguagePicker) {
        LanguagePickerSheet(host = host, onDismiss = { showLanguagePicker = false })
    }

    if (showAddGridDialog) {
        AddCustomGridDialog(
            initialUri = scannedCustomGridUri,
            initialLabel = scannedCustomGridLabel,
            onApplyScannedInviteCode = { code ->
                password = code
                passwordEditedManually = true
            },
            onDismiss = {
                showAddGridDialog = false
                scannedCustomGridUri = ""
                scannedCustomGridLabel = ""
            },
            onAddGrid = { rawUri, nickname ->
                val added = host.addCustomGrid(rawUri, nickname)
                gridKey = added.key
                selectedDest = null
                if (start.startsWith("uri:")) start = "last"
                showAddGridDialog = false
                scannedCustomGridUri = ""
                scannedCustomGridLabel = ""
            },
        )
    }

    pendingRemoveAccount?.let { (profile, gridLabel) ->
        ConfirmDestructiveDialog(
            title = stringResource(R.string.social_confirm_remove_account_title),
            message = stringResource(
                R.string.social_confirm_remove_account_message,
                profile.residentName,
                gridLabel,
            ),
            confirmLabel = stringResource(R.string.social_confirm_remove_account_action),
            onConfirm = {
                pendingRemoveAccount = null
                host.removeSavedAccount(profile)
                val removal = LoginSavedAccountRemovalLogic.applyRemoval(
                    state = LoginSavedAccountFormState(
                        gridKey = gridKey,
                        name = name,
                        password = password,
                        passwordVisible = passwordVisible,
                        passwordEditedManually = passwordEditedManually,
                        mfa = mfa,
                        start = start,
                        customStartMode = customStartMode,
                        customStartInput = customStartInput,
                        selectedFavoriteName = selectedFavoriteName,
                        selectedDest = selectedDest,
                        unlockedAccountKey = unlockedAccountKey,
                        hasSavedPasswordForAccount = hasSavedPasswordForAccount,
                        biometricUnlockError = biometricUnlockError,
                    ),
                    removedProfile = profile,
                    prefsGridKey = prefs.gridKey,
                    prefsRememberedName = prefs.rememberedName,
                )
                val updated = removal.formState
                name = updated.name
                password = updated.password
                passwordVisible = updated.passwordVisible
                passwordEditedManually = updated.passwordEditedManually
                mfa = updated.mfa
                start = updated.start
                customStartMode = updated.customStartMode
                customStartInput = updated.customStartInput
                selectedFavoriteName = updated.selectedFavoriteName
                selectedDest = updated.selectedDest
                unlockedAccountKey = updated.unlockedAccountKey
                hasSavedPasswordForAccount = updated.hasSavedPasswordForAccount
                biometricUnlockError = updated.biometricUnlockError
                if (removal.shouldClearRememberedName) {
                    prefs.rememberedName = ""
                }
                if (removal.shouldClearLoginFormDraft) {
                    host.clearLoginFormDraft()
                }
                if (removal.shouldClearLoginPrompt) {
                    host.clearLoginPrompt()
                }
            },
            onDismiss = { pendingRemoveAccount = null },
            confirmTestTag = "login_remove_account_confirm",
            dismissTestTag = "login_remove_account_dismiss",
        )
    }
}
