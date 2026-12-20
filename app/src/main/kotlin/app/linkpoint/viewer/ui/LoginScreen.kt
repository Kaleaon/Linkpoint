package app.linkpoint.viewer.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.material.icons.filled.Key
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
import app.linkpoint.core.cache.GridCacheKey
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
import app.linkpoint.viewer.DisconnectNotice
import app.linkpoint.viewer.LocalGridRuntime
import app.linkpoint.viewer.LocalGridStatus
import app.linkpoint.viewer.LoginUi
import app.linkpoint.viewer.PendingInboundTextShare
import app.linkpoint.viewer.PendingInboundUpload
import app.linkpoint.viewer.PendingShortcutAction
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.CachedFavoriteLandmark
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.SavedAccountProfile
import app.linkpoint.viewer.disconnectBannerActions
import app.linkpoint.viewer.locale.AppLanguages
import app.linkpoint.viewer.locale.AppLocaleController
import app.linkpoint.viewer.security.BiometricAuthResult
import app.linkpoint.viewer.security.BiometricGate
import app.linkpoint.viewer.security.BiometricGatePolicy
import app.linkpoint.viewer.security.BiometricUnlockAnnouncement
import app.linkpoint.viewer.security.BiometricUnlockAttemptGuard
import app.linkpoint.viewer.security.BiometricUnlockBannerRole
import app.linkpoint.viewer.security.BiometricUnlockFailureReason
import app.linkpoint.viewer.security.BiometricUnlockFeedback
import app.linkpoint.viewer.security.BiometricUnlockFeedbackPolicy
import app.linkpoint.viewer.security.BiometricUnlockOutcome
import app.linkpoint.viewer.security.BiometricUnlockResetEvent
import app.linkpoint.viewer.security.CredentialGetResult
import app.linkpoint.viewer.security.GateDecision
import app.linkpoint.viewer.security.LoginCredentialCodec
import app.linkpoint.viewer.security.LoginCredentialPolicy
import app.linkpoint.viewer.security.ResolvedCredentialIdentity
import app.linkpoint.viewer.security.findActivity
import app.linkpoint.viewer.theme.CardStyle
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LocalCrtEffectsEnabled
import app.linkpoint.viewer.theme.LocalGlassEffectsEnabled
import app.linkpoint.viewer.theme.LocalLargeTypeEnabled
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.LoginHeaderStyle
import app.linkpoint.viewer.theme.LookResolver
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.effectiveFontScale
import app.linkpoint.viewer.theme.opaqueContainerColors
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
import app.linkpoint.viewer.ui.components.ThemedExposedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.UiInteractionSound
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
import app.linkpoint.viewer.ui.components.rememberUiAudioPerformer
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
    var biometricUnlockError by rememberSaveable { mutableStateOf<String?>(null) }
    var biometricUnlockMessageName by rememberSaveable { mutableStateOf<String?>(null) }
    var biometricUnlockToken by rememberSaveable { mutableStateOf(0L) }
    val biometricUnlockRestoredToken = remember { biometricUnlockToken }
    val biometricUnlockFeedback = BiometricUnlockFeedbackPolicy.feedbackForMessageName(biometricUnlockMessageName)
    val passwordFocusRequester = remember { FocusRequester() }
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
                if (gateDecision.blocksCredentialRelease) "" else prefs.savedPassword(gridKey, name),
            )
        }
    }
    var passwordVisible by remember { mutableStateOf(initialDraft?.passwordVisible ?: false) }
    var passwordEditedManually by remember { mutableStateOf(initialDraft?.passwordEditedManually ?: false) }
    val credentialScope = rememberCoroutineScope()
    var credentialManagerLoading by remember { mutableStateOf(false) }
    var credentialManagerFilledAccountKey by remember { mutableStateOf<String?>(null) }
    var start by rememberSaveable { mutableStateOf(prefs.startLocation) }
    val favoriteOptions = remember(gridKey, name, cachedFavoritesRevision, savedAccounts) {
        LoginStartSelectorLogic.buildFavoriteOptions(prefs.loadCachedFavoriteLandmarks(gridKey, name))
    }
    val recentOptions = remember(gridKey, hostRecentTeleports) {
        LoginStartSelectorLogic.buildRecentOptions(prefs.loadRecentTeleportLocations(gridKey))
    }
    var selectedFavoriteName by rememberSaveable {
        mutableStateOf(LoginStartSelectorLogic.matchFavorite(prefs.startLocation, favoriteOptions)?.title)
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
    val pendingHandoff by host.pendingHandoffSession.collectAsState()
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
    var pendingDeleteGrid by remember { mutableStateOf<Grid?>(null) }
    var scannedCustomGridUri by rememberSaveable { mutableStateOf("") }
    var scannedCustomGridLabel by rememberSaveable { mutableStateOf("") }
    var startMenu by remember { mutableStateOf(false) }
    var showAppearance by rememberSaveable { mutableStateOf(false) }
    var showLanguagePicker by rememberSaveable { mutableStateOf(false) }
    var startupOverlay by rememberSaveable { mutableStateOf(StartupOverlay.NONE) }
    var openedDiagnosticsDirectly by rememberSaveable { mutableStateOf(false) }
    var openedFromDeveloperSettings by rememberSaveable { mutableStateOf(false) }
    LoginStartupOverlayNavigationEffect(host, startupOverlay) { target ->
        if (target == StartupOverlay.DIAGNOSTICS) openedDiagnosticsDirectly = true
        if (target == StartupOverlay.MCP_AGENT) openedFromDeveloperSettings = false
        startupOverlay = target
    }
    var compactPane by rememberSaveable { mutableStateOf(CompactLoginPane.SIGN_IN) }
    val working = ui is LoginUi.Working
    LaunchedEffect(working) {
        if (working) {
            pendingRemoveAccount = null
            pendingDeleteGrid = null
        }
    }
    val requestSavedCredentialManagerLogin: (Boolean) -> Unit = { isAutoPrompt ->
        launchCredentialManagerLogin(
            host = host,
            context = context,
            scope = credentialScope,
            working = working,
            credentialManagerLoading = credentialManagerLoading,
            grid = grid,
            gridKey = gridKey,
            customGrids = customGrids,
            customStartMode = customStartMode,
            start = start,
            isAutoPrompt = isAutoPrompt,
            onLoadingChange = { credentialManagerLoading = it },
            onSuccess = { resolved, resolvedPassword, resetStart ->
                if (resetStart) {
                    start = "last"
                    selectedDest = null
                    selectedFavoriteName = null
                }
                credentialManagerFilledAccountKey = "${resolved.gridKey}|${resolved.residentName}"
                gridKey = resolved.gridKey
                host.selectActiveGrid(resolved.gridKey)
                name = resolved.residentName
                password = resolvedPassword
                passwordEditedManually = false
                biometricUnlockError = null
                host.clearLoginPrompt()
            },
        )
    }
    val resetBiometricFeedback: (BiometricUnlockResetEvent) -> Unit = { event ->
        biometricUnlockMessageName = BiometricUnlockFeedbackPolicy.reduce(biometricUnlockFeedback, event)?.message?.name
        biometricUnlockError = null
    }
    val applyBiometricUnlockFeedback: (BiometricUnlockOutcome, Int?) -> Unit = { outcome, errorCode ->
        val feedback = BiometricUnlockFeedbackPolicy.feedbackFor(outcome)
        biometricUnlockMessageName = feedback?.message?.name
        if (feedback != null) biometricUnlockToken = BiometricUnlockFeedbackPolicy.nextAnnouncementToken(biometricUnlockToken)
        biometricUnlockError = formatBiometricUnlockErrorMessage(context, outcome, errorCode)
        if (feedback?.shouldClearSavedPasswordAvailability == true) hasSavedPasswordForAccount = false
        if (feedback?.shouldFocusPasswordField == true) requestPasswordFocusSafely(passwordFocusRequester)
    }
    val unlockGuard = remember { BiometricUnlockAttemptGuard() }
    val currentAccountKey by rememberUpdatedState("$gridKey|$name")
    val requestSavedAccountUnlock: (String, String) -> Unit = { targetGridKey, targetName ->
        val attempt = unlockGuard.begin("$targetGridKey|$targetName")
        if (attempt != null) {
            resetBiometricFeedback(BiometricUnlockResetEvent.UNLOCK_STARTED)
            launchSavedAccountUnlock(
                prefs = prefs,
                context = context,
                biometricAccountUnlockEnabled = biometricAccountUnlockEnabled,
                targetGridKey = targetGridKey,
                targetName = targetName,
                onOutcome = { outcome, errorCode ->
                    if (unlockGuard.complete(attempt, currentAccountKey)) {
                        applyBiometricUnlockFeedback(outcome, errorCode)
                    }
                },
                onUnlocked = { targetKey, stored ->
                    if (unlockGuard.complete(attempt, currentAccountKey)) {
                        unlockedAccountKey = targetKey
                        password = stored
                        passwordEditedManually = false
                        biometricUnlockMessageName = null
                        biometricUnlockError = null
                    }
                },
            )
        }
    }
    LaunchedEffect(gridKey, name, biometricAccountUnlockEnabled) {
        val update = computeAccountSyncUpdate(
            host, prefs, context, gridKey, name, lastAccountKey,
            biometricAccountUnlockEnabled, unlockedAccountKey, credentialManagerFilledAccountKey,
            password, passwordEditedManually, mfa, customStartMode, start,
            selectedFavoriteName, selectedDest, favoriteOptions, recentOptions,
        )
        lastAccountKey = update.accountKey
        unlockedAccountKey = update.unlockedAccountKey
        credentialManagerFilledAccountKey = update.credentialManagerFilledAccountKey
        hasSavedPasswordForAccount = update.hasSavedPasswordForAccount
        password = update.password
        passwordEditedManually = update.passwordEditedManually
        mfa = update.mfa
        start = update.start
        selectedFavoriteName = update.selectedFavoriteName
        selectedDest = update.selectedDest
        if (update.clearBiometricError) resetBiometricFeedback(BiometricUnlockResetEvent.ACCOUNT_OR_GRID_CHANGED)
    }
    LoginAutoPromptAndDeepLinkEffects(
        host = host,
        prefs = prefs,
        gridKey = gridKey,
        gridKind = grid.kind,
        savedAccountsEmpty = savedAccounts.isEmpty(),
        passwordBlank = password.isBlank(),
        working = working,
        pendingLoginDest = pendingLoginDest,
        pendingHandoffGridKey = pendingHandoff?.gridKey,
        pendingShortcutAction = pendingShortcutAction,
        customGrids = customGrids,
        onRequestSavedCredentialLogin = { requestSavedCredentialManagerLogin(true) },
        onApplyPendingHandoffGridKey = { handoffGridKey ->
            gridKey = handoffGridKey
            host.selectActiveGrid(handoffGridKey)
        },
        onApplyPendingLoginDest = { resolvedGridKey, dest ->
            if (resolvedGridKey != null) gridKey = resolvedGridKey
            selectedDest = dest
            selectedFavoriteName = null
            customStartMode = true
            customStartInput = dest.toCoordinatePath()
            start = dest.toStartLocationUri()
            compactPane = CompactLoginPane.SIGN_IN
        },
        onApplyTeleportHomeShortcut = {
            customStartMode = false
            start = "home"
            compactPane = CompactLoginPane.SIGN_IN
        },
        onTosAcceptedLoaded = { tosAccepted = it },
        name = name,
        password = password,
        passwordVisible = passwordVisible,
        passwordEditedManually = passwordEditedManually,
        unlockedAccountKey = unlockedAccountKey,
    )
    LaunchedEffect(ui) {
        if ((ui as? LoginUi.NeedsMfa)?.rejectedCode == true) mfa = ""
    }
    val hasOfflineData = rememberHasOfflineCompanionData(
        host, prefs, savedAccounts, gridKey, name, customGrids,
        cachedFavoritesRevision, hostRecentTeleports, outfitThumbnailRevision,
    )
    val navigateStartupOverlayBack = rememberStartupOverlayBackNavigation(
        startupOverlay = startupOverlay,
        openedDiagnosticsDirectly = openedDiagnosticsDirectly,
        openedFromDeveloperSettings = openedFromDeveloperSettings,
        onClearOpenedDiagnosticsDirectly = { openedDiagnosticsDirectly = false },
        onClearOpenedFromDeveloperSettings = { openedFromDeveloperSettings = false },
        onOverlayChange = { startupOverlay = it },
    )
    if (startupOverlay != StartupOverlay.NONE) {
        LoginStartupOverlay(
            host = host,
            startupOverlay = startupOverlay,
            gridKey = gridKey,
            name = name,
            onBack = navigateStartupOverlayBack,
            onNavigateOverlay = { startupOverlay = it },
            onOpenDiagnosticsFromDev = {
                openedDiagnosticsDirectly = false
                openedFromDeveloperSettings = true
                startupOverlay = StartupOverlay.DIAGNOSTICS
            },
            onOpenMcpFromDev = {
                openedFromDeveloperSettings = true
                startupOverlay = StartupOverlay.MCP_AGENT
            },
            onConnectAndTeleport = { account, item ->
                val outcome = computeOfflineHubConnectOutcome(
                    prefs, context, customGrids, gridKey, name, password,
                    biometricAccountUnlockEnabled, unlockedAccountKey, working, ui, account, item,
                )
                if (outcome.switchingAccount) {
                    host.clearRetainedChat()
                    showDisconnectChatSheet = false
                }
                gridKey = account.gridKey
                host.selectActiveGrid(account.gridKey)
                name = account.residentName
                compactPane = CompactLoginPane.SIGN_IN
                selectedDest = item.destination
                start = item.startLocationUri
                selectedFavoriteName = outcome.selectedFavoriteName
                customStartMode = outcome.customStartMode
                customStartInput = outcome.customStartInput
                startupOverlay = StartupOverlay.NONE
                if (outcome.clearPasswordForBiometric) {
                    password = ""
                    passwordEditedManually = false
                    biometricUnlockError = null
                } else if (outcome.resolvedPassword.isNotEmpty()) {
                    password = outcome.resolvedPassword
                    passwordEditedManually = false
                }
                if (outcome.canAutoLogin) {
                    autoLoginFromOfflineHub(host, account.residentName, item.startLocationUri, outcome, rememberMe, savePassword)
                }
            },
        )
        return
    }
    val applySlurlDestination: (SlurlDestination?, Boolean) -> Unit = { dest, onlyIfGridDiffers ->
        selectedDest = dest
        dest?.let { parsed ->
            start = parsed.toStartLocationUri()
            SlurlParser.resolveGridKey(parsed.gridHost, customGrids)
                ?.takeIf { !onlyIfGridDiffers || it != gridKey }
                ?.let { resolvedKey ->
                    gridKey = resolvedKey
                    host.selectActiveGrid(resolvedKey)
                }
        }
    }
    val formViewState = LoginFormViewState(
        grid = grid, gridKey = gridKey, presetGrids = presetGrids, customGrids = customGrids,
        savedAccounts = savedAccounts, name = name, password = password, passwordVisible = passwordVisible,
        passwordOptional = passwordOptional, passwordEditedManually = passwordEditedManually,
        rememberMe = rememberMe, savePassword = savePassword, mfa = mfa, tosAccepted = tosAccepted,
        working = working, ui = ui, localGridStatus = localGridStatus,
        pendingInboundUpload = pendingInboundUpload, pendingInboundTextShare = pendingInboundTextShare,
        pendingShortcutAction = pendingShortcutAction, autoReconnectState = autoReconnectState,
        disconnectNotice = disconnectNotice, hasRetainedDisconnectChat = hasRetainedDisconnectChat,
        showDisconnectChatSheet = showDisconnectChatSheet, menu = menu, start = start,
        customStartMode = customStartMode, customStartInput = customStartInput, selectedDest = selectedDest,
        selectedFavoriteName = selectedFavoriteName, favoriteOptions = favoriteOptions,
        recentOptions = recentOptions, startMenu = startMenu,
        credentialManagerLoading = credentialManagerLoading,
        hasSavedPasswordForAccount = hasSavedPasswordForAccount, unlockedAccountKey = unlockedAccountKey,
        biometricAccountUnlockEnabled = biometricAccountUnlockEnabled,
        biometricUnlockError = biometricUnlockError,
        biometricUnlockFeedback = biometricUnlockFeedback,
        biometricUnlockToken = biometricUnlockToken,
        biometricUnlockAnnounce = BiometricUnlockFeedbackPolicy.shouldAnnounce(biometricUnlockToken, biometricUnlockRestoredToken),
        passwordFocusRequester = passwordFocusRequester,
        hasOfflineData = hasOfflineData,
    )
    val formCallbacks = LoginFormCallbacks(
        onShowDisconnectChatSheetChange = { showDisconnectChatSheet = it },
        onSelectAccount = { account, selected ->
            if (!working) {
                if (!selected) {
                    host.clearRetainedChat()
                    showDisconnectChatSheet = false
                }
                gridKey = account.gridKey
                host.selectActiveGrid(account.gridKey)
                name = account.residentName
                credentialManagerFilledAccountKey = null
                passwordEditedManually = false
                resetBiometricFeedback(BiometricUnlockResetEvent.ACCOUNT_OR_GRID_CHANGED)
                start = account.startLocation
                val sel = computeSavedAccountSelectionOutcome(prefs, context, biometricAccountUnlockEnabled, unlockedAccountKey, account)
                selectedDest = sel.selectedDest
                selectedFavoriteName = sel.selectedFavoriteName
                customStartMode = sel.customStartMode
                customStartInput = sel.customStartInput
                if (sel.requireBiometricPrompt) {
                    // Explicit unlock only (BiometricUnlockFeedbackPolicy.autoUnlockOnProfileSelection).
                    password = ""
                }
            }
        },
        onRequestRemoveAccount = { account, accGridLabel -> pendingRemoveAccount = account to accGridLabel },
        onMenuChange = { menu = it },
        onSelectGrid = { selectedKey ->
            if (gridKey != selectedKey && !customStartMode && start.startsWith("uri:", ignoreCase = true)) {
                start = "last"
                selectedDest = null
                selectedFavoriteName = null
            }
            gridKey = selectedKey
            host.selectActiveGrid(selectedKey)
            menu = false
        },
        onDeleteCustomGrid = { deletedKey ->
            menu = false
            pendingDeleteGrid = customGrids.firstOrNull { it.key.equals(deletedKey, ignoreCase = true) }
        },
        onRequestAddCustomGrid = { showAddGridDialog = true },
        onNameChange = { name = it },
        onPasswordChange = {
            password = it
            passwordEditedManually = true
            credentialManagerFilledAccountKey = null
            resetBiometricFeedback(BiometricUnlockResetEvent.MANUAL_PASSWORD_EDIT)
        },
        onBeforeSubmitLogin = {
            resetBiometricFeedback(BiometricUnlockResetEvent.LOGIN_OR_RECONNECT_SUBMITTED)
        },
        onTogglePasswordVisible = { passwordVisible = !passwordVisible },
        onMfaChange = { raw -> mfa = LoginMfaUiLogic.filterMfaInput(raw) },
        onRequestCredentialManager = requestSavedCredentialManagerLogin,
        onRequestBiometricUnlock = requestSavedAccountUnlock,
        onStartMenuChange = { startMenu = it },
        onSelectPresetStart = { preset ->
            customStartMode = false
            selectedDest = null
            selectedFavoriteName = null
            start = preset
            startMenu = false
        },
        onSelectFavorite = { fav ->
            customStartMode = false
            selectedDest = fav.destination
            selectedFavoriteName = fav.title
            start = fav.startUri
            startMenu = false
        },
        onSelectRecent = { recent ->
            customStartMode = false
            selectedDest = recent.destination
            selectedFavoriteName = null
            start = recent.startUri
            startMenu = false
        },
        onSelectCustomMode = {
            customStartMode = true
            selectedFavoriteName = null
            applySlurlDestination(SlurlParser.parse(customStartInput), false)
            startMenu = false
        },
        onCustomStartInputChange = { raw ->
            customStartInput = raw
            applySlurlDestination(SlurlParser.parse(raw), true)
        },
        onApplyScannedSlurl = { dest, rawUrl ->
            customStartMode = true
            selectedFavoriteName = null
            customStartInput = dest?.toCoordinatePath() ?: rawUrl
            applySlurlDestination(dest, false)
        },
        onConfirmScannedLocalRegion = { scanned ->
            scannedCustomGridUri = scanned.loginUrl
            scannedCustomGridLabel = scanned.label ?: context.getString(R.string.shell_local_region_default_name)
            password = scanned.inviteCode
            passwordEditedManually = true
            showAddGridDialog = true
        },
        onRememberMeChange = { checked ->
            rememberMe = checked
            if (!checked) savePassword = false
        },
        onSavePasswordChange = { checked ->
            savePassword = checked
            if (checked) rememberMe = true
        },
        onClearSavedPassword = {
            host.clearSavedPasswordFor(grid.key, name)
            host.clearLoginFormDraft()
            hasSavedPasswordForAccount = false
            unlockedAccountKey = null
            credentialManagerFilledAccountKey = null
            biometricUnlockError = null
            password = ""
            passwordEditedManually = false
        },
        onTosAcceptedChange = { checked ->
            tosAccepted = checked
            prefs.setTosAccepted(grid.key, checked)
        },
        onOpenOfflineHub = { startupOverlay = StartupOverlay.OFFLINE_HUB },
    )
    val loginFormCard: @Composable (Modifier) -> Unit = { containerMod ->
        LoginFormCard(host = host, state = formViewState, callbacks = formCallbacks, modifier = containerMod)
    }
    LoginResponsiveLayout(
        host = host,
        grid = grid,
        selectedDest = selectedDest,
        paletteKey = paletteKey,
        layoutKey = layoutKey,
        appLanguageTag = appLanguageTag,
        compactPane = compactPane,
        savedReports = savedReports,
        loginFormCard = loginFormCard,
        onOpenLanguagePicker = { showLanguagePicker = true },
        onOpenSound = { startupOverlay = StartupOverlay.SOUND },
        onOpenAppearance = { showAppearance = true },
        onOpenSettings = { startupOverlay = StartupOverlay.SETTINGS },
        onCompactPaneChange = { compactPane = it },
        onSelectSplashDestination = { dest, switchToSignIn ->
            selectedDest = dest
            customStartMode = true
            customStartInput = dest.toCoordinatePath()
            start = dest.toStartLocationUri()
            if (switchToSignIn) compactPane = CompactLoginPane.SIGN_IN
        },
        onClearSplashDestination = {
            selectedDest = null
            customStartMode = false
            customStartInput = ""
            start = "last"
        },
        onOpenCrashDiagnostics = {
            openedDiagnosticsDirectly = true
            startupOverlay = StartupOverlay.DIAGNOSTICS
        },
    )
    LoginModalDialogs(
        host = host,
        pendingCrash = pendingCrash,
        working = working,
        startupOverlay = startupOverlay,
        showAppearance = showAppearance,
        onDismissAppearance = { showAppearance = false },
        showLanguagePicker = showLanguagePicker,
        onDismissLanguagePicker = { showLanguagePicker = false },
        showAddGridDialog = showAddGridDialog,
        scannedCustomGridUri = scannedCustomGridUri,
        scannedCustomGridLabel = scannedCustomGridLabel,
        onApplyScannedInviteCode = { code ->
            password = code
            passwordEditedManually = true
        },
        onDismissAddGrid = {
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
        pendingRemoveAccount = pendingRemoveAccount,
        onConfirmRemoveAccount = { profile ->
            pendingRemoveAccount = null
            val updated = performSavedAccountRemoval(
                host = host,
                prefs = prefs,
                profile = profile,
                state = LoginSavedAccountFormState(
                    gridKey, name, password, passwordVisible, passwordEditedManually, mfa, start,
                    customStartMode, customStartInput, selectedFavoriteName, selectedDest,
                    unlockedAccountKey, hasSavedPasswordForAccount, biometricUnlockError,
                ),
            )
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
        },
        onDismissRemoveAccount = { pendingRemoveAccount = null },
        pendingDeleteGrid = pendingDeleteGrid,
        customGrids = customGrids,
        savedAccounts = savedAccounts,
        onConfirmDeleteCustomGrid = { deletedKey ->
            pendingDeleteGrid = null
            if (performCustomGridDeletion(host, gridKey, deletedKey)) {
                gridKey = Grid.AGNI.key
                selectedDest = null
                selectedFavoriteName = null
                if (start.startsWith("uri:", ignoreCase = true)) start = "last"
            }
        },
        onDismissDeleteCustomGrid = { pendingDeleteGrid = null },
    )
}

private fun performCustomGridDeletion(
    host: ViewerHost,
    activeGridKey: String,
    deletedKey: String,
): Boolean {
    host.deleteCustomGrid(deletedKey)
    return activeGridKey.equals(deletedKey, ignoreCase = true)
}

@Composable
private fun LoginStartupOverlayNavigationEffect(
    host: ViewerHost,
    startupOverlay: StartupOverlay,
    onNavigateToOverlay: (StartupOverlay) -> Unit,
) {
    LaunchedEffect(startupOverlay) {
        host.reportStartupOverlay(startupOverlay.name)
    }
    val mcpOverlayReq by host.pendingStartupOverlayNavigation.collectAsState()
    LaunchedEffect(mcpOverlayReq) {
        val req = mcpOverlayReq ?: return@LaunchedEffect
        StartupOverlay.entries.firstOrNull { it.name.equals(req.second, ignoreCase = true) }?.let(onNavigateToOverlay)
        host.consumeStartupOverlayNavigation(req.first)
    }
}

@Composable
private fun LoginAutoPromptAndDeepLinkEffects(
    host: ViewerHost,
    prefs: Prefs,
    gridKey: String,
    gridKind: DestinationKind,
    savedAccountsEmpty: Boolean,
    passwordBlank: Boolean,
    working: Boolean,
    pendingLoginDest: SlurlDestination?,
    pendingHandoffGridKey: String?,
    pendingShortcutAction: PendingShortcutAction?,
    customGrids: List<Grid>,
    onRequestSavedCredentialLogin: () -> Unit,
    onApplyPendingHandoffGridKey: (String) -> Unit,
    onApplyPendingLoginDest: (resolvedGridKey: String?, dest: SlurlDestination) -> Unit,
    onApplyTeleportHomeShortcut: () -> Unit,
    onTosAcceptedLoaded: (Boolean) -> Unit,
    name: String,
    password: String,
    passwordVisible: Boolean,
    passwordEditedManually: Boolean,
    unlockedAccountKey: String?,
) {
    LaunchedEffect(savedAccountsEmpty, gridKind) {
        if (LoginCredentialPolicy.shouldAutoPromptOnLaunch(
                savedAccountsEmpty = savedAccountsEmpty,
                passwordBlank = passwordBlank,
                isWorking = working,
                isLindenGrid = gridKind == DestinationKind.LINDEN_GRID,
                alreadyAttemptedThisSession = host.credentialAutoPromptAttemptedThisSession,
                dismissedThisSession = host.credentialPromptDismissedThisSession,
            )
        ) {
            host.markCredentialAutoPromptAttempted()
            onRequestSavedCredentialLogin()
        }
    }

    LaunchedEffect(pendingLoginDest, customGrids) {
        val dest = pendingLoginDest ?: return@LaunchedEffect
        val resolvedGridKey = SlurlParser.resolveGridKey(dest.gridHost, customGrids)
        onApplyPendingLoginDest(resolvedGridKey, dest)
        host.consumePendingLoginDestination()
    }

    LaunchedEffect(pendingHandoffGridKey, customGrids) {
        val handoffGridKey = pendingHandoffGridKey?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val known = Grid.ALL.any { it.key == handoffGridKey } || customGrids.any { it.key == handoffGridKey }
        if (known && gridKey != handoffGridKey) {
            onApplyPendingHandoffGridKey(handoffGridKey)
        }
    }

    LaunchedEffect(pendingShortcutAction) {
        if (pendingShortcutAction is PendingShortcutAction.TeleportHome) {
            onApplyTeleportHomeShortcut()
        }
    }

    LaunchedEffect(gridKey) {
        onTosAcceptedLoaded(prefs.tosAccepted(gridKey))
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
}

@Composable
private fun LoginStartupOverlay(
    host: ViewerHost,
    startupOverlay: StartupOverlay,
    gridKey: String,
    name: String,
    onBack: () -> Unit,
    onNavigateOverlay: (StartupOverlay) -> Unit,
    onOpenDiagnosticsFromDev: () -> Unit,
    onOpenMcpFromDev: () -> Unit,
    onConnectAndTeleport: (OfflineHubAccountOption, OfflineLandmarkItem) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val navigateStartupOverlayBack = onBack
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
                    playInteractionSound = false,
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
                    onOpenControls = { onNavigateOverlay(StartupOverlay.CONTROLS) },
                    onOpenDeveloperSettings = { onNavigateOverlay(StartupOverlay.DEVELOPER_SETTINGS) },
                )

                StartupOverlay.CONTROLS -> ControlsSettingsScreen(host)

                StartupOverlay.DEVELOPER_SETTINGS -> DeveloperSettingsScreen(
                    host = host,
                    onOpenBugReports = onOpenDiagnosticsFromDev,
                    onOpenMcpAgent = onOpenMcpFromDev,
                )

                StartupOverlay.DIAGNOSTICS -> DiagnosticsAndBugReportsContent(host)

                StartupOverlay.MCP_AGENT -> McpControlCenterScreen(host)

                StartupOverlay.OFFLINE_HUB -> OfflineCompanionHubScreen(
                    host = host,
                    currentGridKey = gridKey,
                    currentResidentName = name,
                    onConnectAndTeleport = onConnectAndTeleport,
                )

                StartupOverlay.NONE -> Unit
            }
        }
    }
}

@Composable
private fun LoginFormCardContainer(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    LoginCardShell(
        layout = LocalLinkpointLayout.current,
        look = LocalLinkpointLook.current,
        glassEnabled = LocalGlassEffectsEnabled.current,
        modifier = modifier,
        formContent = content,
    )
}

@Composable
private fun ColumnScope.LoginBrandHeader(
    brandHeader: String,
) {
    val crtEnabled = LocalCrtEffectsEnabled.current
    val layout = LocalLinkpointLayout.current
    val cs = MaterialTheme.colorScheme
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
                horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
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
                verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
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
                verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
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
            val pillColors = cs.opaqueContainerColors(ContainerTone.PRIMARY)
            Surface(
                shape = look.badgeShape,
                color = pillColors.container,
                border = BorderStroke(1.dp, cs.onSurface.copy(alpha = 0.18f)),
                modifier = Modifier.testTag("login_header_liquid_glass"),
            ) {
                Text(
                    text = stringResource(R.string.shell_login_liquid_glass_grid_access),
                    style = MaterialTheme.typography.labelSmall,
                    color = pillColors.content,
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
                horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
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
                horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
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
                verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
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
                    horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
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
                verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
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
        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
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
}

@Composable
private fun ColumnScope.LoginStatusBanners(
    host: ViewerHost,
    grid: Grid,
    name: String,
    password: String,
    passwordOptional: Boolean,
    passwordEditedManually: Boolean,
    rememberMe: Boolean,
    savePassword: Boolean,
    mfa: String,
    effectiveTosAccepted: Boolean,
    working: Boolean,
    pendingInboundUpload: PendingInboundUpload?,
    pendingInboundTextShare: PendingInboundTextShare?,
    pendingShortcutAction: PendingShortcutAction?,
    autoReconnectState: AutoReconnectState,
    disconnectNotice: DisconnectNotice?,
    hasRetainedDisconnectChat: Boolean,
    showDisconnectChatSheet: Boolean,
    onShowDisconnectChatSheetChange: (Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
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

        is PendingInboundUpload.LocalTexturePromotion ->
            stringResource(R.string.inbound_share_login_ready_image, upload.displayName)

        null -> when (val textShare = pendingInboundTextShare) {
            null -> when (val shortcut = pendingShortcutAction) {
                PendingShortcutAction.TeleportHome ->
                    stringResource(R.string.inbound_share_login_ready_home)

                is PendingShortcutAction.TeleportLandmark ->
                    stringResource(R.string.inbound_share_login_ready_landmark, shortcut.landmarkName)

                is PendingShortcutAction.TeleportLocation ->
                    stringResource(R.string.inbound_share_login_ready_landmark, shortcut.landmarkName)

                is PendingShortcutAction.EquipOutfit ->
                    stringResource(R.string.inbound_share_login_ready_outfit, shortcut.outfitName)

                is PendingShortcutAction.OpenFriendIm ->
                    stringResource(R.string.inbound_share_login_ready_friend_im, shortcut.friendName)

                is PendingShortcutAction.OpenFriendProfile ->
                    stringResource(R.string.inbound_share_login_ready_friend_profile, shortcut.friendName)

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
        val bannerLook = LocalLinkpointLook.current
        ThemedSurface(
            role = ThemedSurfaceRole.CARD,
            containerColor = cs.primaryContainer.copy(alpha = 0.2f),
            contentColor = cs.primary,
            border = BorderStroke(bannerLook.controlBorderWidth.coerceAtLeast(1.dp), cs.primary.copy(alpha = 0.35f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("login_pending_inbound_banner"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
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
        val reconnectColors = cs.opaqueContainerColors(ContainerTone.SECONDARY)
        ThemedSurface(
            role = ThemedSurfaceRole.CARD,
            containerColor = reconnectColors.container,
            contentColor = reconnectColors.content,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("login_auto_reconnect_banner"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(LocalLinkpointLook.current.densityTokens.cardPadding),
                verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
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
        val bannerActions = disconnectBannerActions(notice.kicked, hasRetainedDisconnectChat)
        val canReconnect =
            bannerActions.showReconnect && !working && name.isNotBlank() &&
                (password.isNotEmpty() || passwordOptional) && effectiveTosAccepted
        val reconnectLabel = if (!notice.regionName.isNullOrBlank()) {
            stringResource(R.string.login_reconnect_region, notice.regionName)
        } else {
            stringResource(R.string.login_reconnect_generic)
        }
        val disconnectLook = LocalLinkpointLook.current
        val disconnectColors = cs.opaqueContainerColors(ContainerTone.ERROR)
        ThemedSurface(
            role = ThemedSurfaceRole.CARD,
            containerColor = disconnectColors.container,
            contentColor = disconnectColors.content,
            border = BorderStroke(disconnectLook.controlBorderWidth.coerceAtLeast(1.dp), cs.error.copy(alpha = 0.45f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("login_disconnect_banner"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(LocalLinkpointLook.current.densityTokens.cardPadding),
                verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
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
                        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint = disconnectColors.content,
                            modifier = Modifier.size(22.dp),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = stringResource(
                                    if (notice.kicked) {
                                        R.string.login_disconnect_kicked_title
                                    } else {
                                        R.string.login_disconnect_title
                                    },
                                ),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = disconnectColors.content,
                            )
                            Text(
                                text = notice.typedReason.formatLocalized(notice.regionName),
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurface,
                                modifier = Modifier.linkpointAssertiveAlert(),
                            )
                        }
                    }
                    if (bannerActions.showDismiss) {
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
                }
                if (bannerActions.showReconnect) {
                    ThemedButton(
                        onClick = {
                            host.login(
                                grid,
                                name,
                                password,
                                rememberMe,
                                "last",
                                mfa,
                                savePassword,
                                effectiveTosAccepted,
                                passwordEditedManually = passwordEditedManually,
                            )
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
                }
                if (bannerActions.showAcknowledge) {
                    ThemedButton(
                        onClick = { host.dismissDisconnectNotice() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("login_disconnect_acknowledge"),
                    ) {
                        Text(stringResource(R.string.login_disconnect_acknowledge))
                    }
                }
                if (bannerActions.showViewChat) {
                    ThemedButton(
                        onClick = { onShowDisconnectChatSheetChange(true) },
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
                onDismiss = { onShowDisconnectChatSheetChange(false) },
                onReconnect = {
                    host.login(
                        grid,
                        name,
                        password,
                        rememberMe,
                        "last",
                        mfa,
                        savePassword,
                        effectiveTosAccepted,
                        passwordEditedManually = passwordEditedManually,
                    )
                },
            )
        }
    }
}

@Composable
private fun ColumnScope.LoginSavedAccountsSection(
    savedAccounts: List<SavedAccountProfile>,
    customGrids: List<Grid>,
    gridKey: String,
    name: String,
    working: Boolean,
    onSelectAccount: (SavedAccountProfile, Boolean) -> Unit,
    onRequestRemoveAccount: (SavedAccountProfile, String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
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
            ThemedFlowActionRow(
                modifier = Modifier.selectableGroup(),
                horizontalSpacing = 6.dp,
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
                            onClick = { onSelectAccount(account, selected) },
                            modifier = Modifier.testTag("login_saved_account_${account.gridKey}_${account.residentName}"),
                        )
                        ThemedIconButton(
                            onClick = { onRequestRemoveAccount(account, accGridLabel) },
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
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ColumnScope.LoginGridSelectorField(
    grid: Grid,
    presetGrids: List<Grid>,
    customGrids: List<Grid>,
    menu: Boolean,
    onMenuChange: (Boolean) -> Unit,
    onSelectGrid: (String) -> Unit,
    onDeleteCustomGrid: (String) -> Unit,
    onRequestAddCustomGrid: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    ExposedDropdownMenuBox(expanded = menu, onExpandedChange = onMenuChange) {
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
        ThemedExposedDropdownMenu(expanded = menu, onDismissRequest = { onMenuChange(false) }) {
            for (g in presetGrids) {
                ThemedDropdownMenuItem(
                    text = { Text(g.label) },
                    onClick = { onSelectGrid(g.key) },
                    modifier = Modifier.testTag("login_preset_grid_${g.key}"),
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
                                onClick = { onDeleteCustomGrid(g.key) },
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
                        onClick = { onSelectGrid(g.key) },
                        modifier = Modifier.testTag("login_custom_grid_${g.key}"),
                    )
                }
            }
            HorizontalDivider(color = cs.outlineVariant)
            ThemedDropdownMenuItem(
                leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text(stringResource(R.string.shell_login_add_custom_grid)) },
                onClick = onRequestAddCustomGrid,
                modifier = Modifier.testTag("login_add_custom_grid"),
            )
        }
    }
}

@Composable
private fun ColumnScope.LoginCredentialsFieldsSection(
    gridKey: String,
    name: String,
    onNameChange: (String) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    passwordVisible: Boolean,
    onTogglePasswordVisible: () -> Unit,
    passwordOptional: Boolean,
    working: Boolean,
    credentialManagerLoading: Boolean,
    hasSavedPasswordForAccount: Boolean,
    unlockedAccountKey: String?,
    biometricAccountUnlockEnabled: Boolean,
    biometricUnlockError: String?,
    biometricUnlockFeedback: BiometricUnlockFeedback?,
    biometricUnlockToken: Long,
    biometricUnlockAnnounce: Boolean,
    passwordFocusRequester: FocusRequester,
    needsMfa: LoginUi.NeedsMfa?,
    showMfaField: Boolean,
    mfa: String,
    onMfaChange: (String) -> Unit,
    canSubmit: Boolean,
    onSubmitLogin: () -> Unit,
    onRequestCredentialManager: (Boolean) -> Unit,
    onRequestBiometricUnlock: (String, String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    ThemedTextField(
        value = name,
        onValueChange = onNameChange,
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
        onValueChange = onPasswordChange,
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
                if (canSubmit) onSubmitLogin()
            },
        ),
        trailingIcon = {
            ThemedIconButton(
                onClick = onTogglePasswordVisible,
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
            .focusRequester(passwordFocusRequester)
            .linkpointAutofill(ContentType.Password)
            .testTag("login_password_input"),
    )
    ThemedButton(
        onClick = { onRequestCredentialManager(false) },
        enabled = !working && !credentialManagerLoading,
        variant = ThemedButtonVariant.OUTLINED,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("login_use_saved_credential_button"),
    ) {
        Icon(
            imageVector = Icons.Filled.Key,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.shell_login_use_saved_login))
    }
    val savedPasswordLocked =
        hasSavedPasswordForAccount &&
            password.isEmpty() &&
            unlockedAccountKey != "$gridKey|$name" &&
            BiometricGatePolicy.evaluateSavedAccountGate(
                enabled = biometricAccountUnlockEnabled,
                hasSavedCredential = true,
                capability = BiometricGate.capability(context),
            ).blocksCredentialRelease
    if (savedPasswordLocked) {
        ThemedButton(
            onClick = { onRequestBiometricUnlock(gridKey, name) },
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
        val feedback = biometricUnlockFeedback
        // Keyed by the announce-once token: a new identical failure is a
        // new node and re-announces; a restored banner (announce=false)
        // renders without a live region so rotation stays silent.
        key(biometricUnlockToken) {
            Text(
                text = errText,
                color = if (feedback?.bannerRole == BiometricUnlockBannerRole.STATUS) {
                    cs.onSurfaceVariant
                } else {
                    cs.error
                },
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .then(
                        when {
                            !biometricUnlockAnnounce -> Modifier

                            feedback?.announcement == BiometricUnlockAnnouncement.ASSERTIVE ->
                                Modifier.linkpointAssertiveAlert()

                            else -> Modifier.linkpointPoliteStatus()
                        },
                    )
                    .testTag("login_biometric_unlock_error"),
            )
        }
    }
    if (needsMfa != null) {
        Text(
            text = needsMfa.typedReason?.formatLocalized() ?: needsMfa.message,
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
            onValueChange = onMfaChange,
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
                    if (canSubmit) onSubmitLogin()
                },
            ),
            modifier = Modifier
                .fillMaxWidth()
                .linkpointAutofill(ContentType.SmsOtpCode)
                .linkpointFieldError(mfaError)
                .testTag("login_mfa_input"),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ColumnScope.LoginStartLocationSection(
    host: ViewerHost,
    start: String,
    customStartMode: Boolean,
    customStartInput: String,
    selectedDest: SlurlDestination?,
    selectedFavoriteName: String?,
    favoriteOptions: List<LoginStartOption>,
    recentOptions: List<LoginStartOption>,
    startMenu: Boolean,
    working: Boolean,
    onStartMenuChange: (Boolean) -> Unit,
    onSelectPresetStart: (String) -> Unit,
    onSelectFavorite: (LoginStartOption) -> Unit,
    onSelectRecent: (LoginStartOption) -> Unit,
    onSelectCustomMode: () -> Unit,
    onCustomStartInputChange: (String) -> Unit,
    onApplyScannedSlurl: (SlurlDestination?, String) -> Unit,
    onConfirmScannedLocalRegion: (PairingPayload.LocalRegion) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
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
    ExposedDropdownMenuBox(expanded = startMenu, onExpandedChange = onStartMenuChange) {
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
        ThemedExposedDropdownMenu(expanded = startMenu, onDismissRequest = { onStartMenuChange(false) }) {
            val isLastSelected = startSelectionKind == StartSelectionKind.LAST
            ThemedDropdownMenuItem(
                selected = isLastSelected,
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
                onClick = { onSelectPresetStart("last") },
                modifier = Modifier
                    .background(if (isLastSelected) cs.primaryContainer.copy(alpha = 0.15f) else Color.Transparent)
                    .testTag("login_start_option_last"),
            )
            val isHomeSelected = startSelectionKind == StartSelectionKind.HOME
            ThemedDropdownMenuItem(
                selected = isHomeSelected,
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
                onClick = { onSelectPresetStart("home") },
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
                        selected = isSelected,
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
                                    color = if (isSelected) cs.onSurface else cs.onSurfaceVariant,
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
                        onClick = { onSelectFavorite(fav) },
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
                        selected = isSelected,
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
                                    color = if (isSelected) cs.onSurface else cs.onSurfaceVariant,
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
                        onClick = { onSelectRecent(recent) },
                        modifier = Modifier
                            .background(if (isSelected) cs.primaryContainer.copy(alpha = 0.15f) else Color.Transparent)
                            .testTag("login_start_recent_$index"),
                    )
                }
            }
            HorizontalDivider(color = cs.outlineVariant)
            ThemedDropdownMenuItem(
                selected = customStartMode,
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
                onClick = onSelectCustomMode,
                modifier = Modifier.testTag("login_start_option_custom"),
            )
        }
    }
    val qrContext = LocalContext.current
    var pendingScannedLocalRegion by remember { mutableStateOf<PairingPayload.LocalRegion?>(null) }
    var qrScanNotice by remember { mutableStateOf<String?>(null) }

    val launchLoginQrScanner = rememberQrScannerLauncher(
        onPayloadScanned = { payload ->
            qrScanNotice = null
            when (payload) {
                is PairingPayload.Slurl -> {
                    val dest = payload.destination ?: SlurlParser.parseUrl(payload.rawUrl)
                    onApplyScannedSlurl(dest, payload.rawUrl)
                    if (dest != null) {
                        qrScanNotice = qrContext.getString(R.string.shell_login_qr_destination_set, dest.toDisplayLabel())
                    }
                }

                is PairingPayload.LocalRegion -> {
                    pendingScannedLocalRegion = payload
                }

                is PairingPayload.McpClient -> {
                    qrScanNotice = qrContext.getString(R.string.shell_login_qr_mcp_hint)
                }

                is PairingPayload.RoutineTrigger -> {
                    qrScanNotice = qrContext.getString(R.string.shell_login_qr_routine_hint)
                }
            }
        },
        onScanError = { message ->
            qrScanNotice = message
        },
    )

    val pendingHostLocalRegion by host.pendingLocalRegionPairing.collectAsState()
    val activeLocalRegionConfirm = pendingScannedLocalRegion ?: pendingHostLocalRegion
    if (activeLocalRegionConfirm != null) {
        val scanned = activeLocalRegionConfirm
        val fromHost = pendingScannedLocalRegion == null
        ScannedLocalRegionConfirmDialog(
            payload = scanned,
            onConfirm = {
                onConfirmScannedLocalRegion(scanned)
                pendingScannedLocalRegion = null
                if (fromHost) {
                    host.dismissLocalRegionPairing()
                }
            },
            onDismiss = {
                pendingScannedLocalRegion = null
                if (fromHost) {
                    host.dismissLocalRegionPairing()
                }
            },
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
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
            onValueChange = onCustomStartInputChange,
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
                        Text(stringResource(R.string.shell_login_destination, selectedDest.toDisplayLabel()))
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .linkpointFieldError(customStartError)
                .testTag("login_custom_start_input"),
        )
    }
}

@Composable
private fun ColumnScope.LoginRememberAndTosSection(
    grid: Grid,
    working: Boolean,
    rememberMe: Boolean,
    onRememberMeChange: (Boolean) -> Unit,
    savePassword: Boolean,
    onSavePasswordChange: (Boolean) -> Unit,
    hasSavedPasswordForAccount: Boolean,
    onClearSavedPassword: () -> Unit,
    requiresTos: Boolean,
    tosAccepted: Boolean,
    onTosAcceptedChange: (Boolean) -> Unit,
    localGridStatus: LocalGridStatus,
) {
    val cs = MaterialTheme.colorScheme
    val uriHandler = LocalUriHandler.current
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        ThemedCheckboxRow(
            title = stringResource(R.string.shell_login_remember_name),
            checked = rememberMe,
            onCheckedChange = onRememberMeChange,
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
                onCheckedChange = onSavePasswordChange,
                enabled = !working,
                modifier = Modifier
                    .weight(1f)
                    .testTag("login_save_password_checkbox"),
            )
            if (hasSavedPasswordForAccount) {
                ThemedButton(
                    onClick = onClearSavedPassword,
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
                onCheckedChange = onTosAcceptedChange,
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
            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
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
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.LoginSubmitAndFooterSection(
    host: ViewerHost,
    grid: Grid,
    ui: LoginUi,
    needsMfa: LoginUi.NeedsMfa?,
    working: Boolean,
    canSubmit: Boolean,
    submitBlocker: LoginSubmitBlocker?,
    hasOfflineData: Boolean,
    savePassword: Boolean,
    onSubmitLogin: () -> Unit,
    onOpenOfflineHub: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val layout = LocalLinkpointLayout.current
    val uriHandler = LocalUriHandler.current
    LoginHandoffBanner(host = host)
    val registerUrl = remember(grid) { LoginRecoveryUiLogic.registerUrl(grid) }
    val passwordUrl = remember(grid) { LoginRecoveryUiLogic.passwordUrl(grid) }
    val helpUrl = remember(grid) { LoginRecoveryUiLogic.helpUrl(grid) }
    when (val u = ui) {
        is LoginUi.Failed -> {
            LoginFailedErrorCard(
                failed = u,
                grid = grid,
                host = host,
                passwordUrl = passwordUrl,
                helpUrl = helpUrl,
                working = working,
                canSubmit = canSubmit,
                onRetry = onSubmitLogin,
                onOpenUri = { url -> val _ = runCatching { uriHandler.openUri(url) } },
            )
        }

        else -> Unit
    }
    if (working) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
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
            onClick = onSubmitLogin,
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
                horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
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
            onClick = onOpenOfflineHub,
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
            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LoginTopBar(
    host: ViewerHost,
    wideLayout: Boolean,
    wrapTopBar: Boolean,
    paletteKey: String,
    layoutKey: String,
    appLanguageTag: String,
    onOpenLanguagePicker: () -> Unit,
    onOpenSound: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val audioSettings by host.audioSettings.collectAsState()
    val topBarModifier = Modifier
        .widthIn(max = if (wideLayout) 1100.dp else 540.dp)
        .fillMaxWidth()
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
            onClick = onOpenLanguagePicker,
            variant = ThemedButtonVariant.OUTLINED,
            contentPadding = LocalLinkpointLook.current.densityTokens.cardContentPadding,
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
            onClick = onOpenSound,
            variant = ThemedButtonVariant.OUTLINED,
            contentPadding = LocalLinkpointLook.current.densityTokens.cardContentPadding,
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
            onClick = onOpenAppearance,
            contentPadding = LocalLinkpointLook.current.densityTokens.cardContentPadding,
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
            onClick = onOpenSettings,
            contentPadding = LocalLinkpointLook.current.densityTokens.cardContentPadding,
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
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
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
}

@Composable
private fun LoginModalDialogs(
    host: ViewerHost,
    pendingCrash: BugReport?,
    working: Boolean,
    startupOverlay: StartupOverlay,
    showAppearance: Boolean,
    onDismissAppearance: () -> Unit,
    showLanguagePicker: Boolean,
    onDismissLanguagePicker: () -> Unit,
    showAddGridDialog: Boolean,
    scannedCustomGridUri: String,
    scannedCustomGridLabel: String,
    onApplyScannedInviteCode: (String) -> Unit,
    onDismissAddGrid: () -> Unit,
    onAddGrid: suspend (String, String) -> Unit,
    pendingRemoveAccount: Pair<SavedAccountProfile, String>?,
    onConfirmRemoveAccount: (SavedAccountProfile) -> Unit,
    onDismissRemoveAccount: () -> Unit,
    pendingDeleteGrid: Grid?,
    customGrids: List<Grid>,
    savedAccounts: List<SavedAccountProfile>,
    onConfirmDeleteCustomGrid: (String) -> Unit,
    onDismissDeleteCustomGrid: () -> Unit,
) {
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
        AppearanceBottomSheet(host = host, onDismiss = onDismissAppearance)
    }

    if (showLanguagePicker) {
        LanguagePickerSheet(host = host, onDismiss = onDismissLanguagePicker)
    }

    if (showAddGridDialog) {
        AddCustomGridDialog(
            initialUri = scannedCustomGridUri,
            initialLabel = scannedCustomGridLabel,
            onApplyScannedInviteCode = onApplyScannedInviteCode,
            onDismiss = onDismissAddGrid,
            onAddGrid = onAddGrid,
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
            onConfirm = { onConfirmRemoveAccount(profile) },
            onDismiss = onDismissRemoveAccount,
            confirmTestTag = "login_remove_account_confirm",
            dismissTestTag = "login_remove_account_dismiss",
        )
    }

    pendingDeleteGrid?.let { targetGrid ->
        val affectedAccountCount = remember(targetGrid, customGrids, savedAccounts) {
            countAffectedSavedAccountsForCustomGrid(targetGrid, customGrids, savedAccounts)
        }
        val message = if (affectedAccountCount > 0) {
            pluralStringResource(
                R.plurals.shell_login_confirm_delete_grid_message_with_accounts,
                affectedAccountCount,
                targetGrid.label,
                affectedAccountCount,
            )
        } else {
            stringResource(
                R.string.shell_login_confirm_delete_grid_message_no_accounts,
                targetGrid.label,
            )
        }
        ConfirmDestructiveDialog(
            title = stringResource(R.string.shell_login_confirm_delete_grid_title),
            message = message,
            confirmLabel = stringResource(R.string.shell_login_confirm_delete_grid_action),
            onConfirm = { onConfirmDeleteCustomGrid(targetGrid.key) },
            onDismiss = onDismissDeleteCustomGrid,
            confirmTestTag = "login_delete_grid_confirm",
            dismissTestTag = "login_delete_grid_dismiss",
        )
    }
}

internal fun countAffectedSavedAccountsForCustomGrid(
    grid: Grid,
    customGrids: List<Grid>,
    savedAccounts: List<SavedAccountProfile>,
): Int = Prefs.countAffectedSavedAccountsForCustomGrid(grid, customGrids, savedAccounts)

private fun launchCredentialManagerLogin(
    host: ViewerHost,
    context: android.content.Context,
    scope: kotlinx.coroutines.CoroutineScope,
    working: Boolean,
    credentialManagerLoading: Boolean,
    grid: Grid,
    gridKey: String,
    customGrids: List<Grid>,
    customStartMode: Boolean,
    start: String,
    isAutoPrompt: Boolean,
    onLoadingChange: (Boolean) -> Unit,
    onSuccess: (ResolvedCredentialIdentity, String, Boolean) -> Unit,
) {
    if (!working && !credentialManagerLoading && grid.kind == DestinationKind.LINDEN_GRID) {
        val activity = context.findActivity()
        if (activity != null) {
            onLoadingChange(true)
            scope.launch {
                try {
                    when (val result = host.credentialGateway.getPasswordCredential(activity)) {
                        is CredentialGetResult.Success -> {
                            val resolved = LoginCredentialCodec.parseIdentifier(
                                rawId = result.id,
                                fallbackGridKey = gridKey,
                                availableGrids = customGrids,
                            )
                            val resetStart =
                                gridKey != resolved.gridKey && !customStartMode && start.startsWith("uri:", ignoreCase = true)
                            onSuccess(resolved, result.password, resetStart)
                        }

                        CredentialGetResult.Cancelled -> {
                            host.markCredentialPromptDismissed()
                        }

                        CredentialGetResult.NoCredential,
                        CredentialGetResult.Unsupported,
                        is CredentialGetResult.Failed,
                        -> {
                            if (isAutoPrompt) {
                                host.markCredentialAutoPromptAttempted()
                            }
                        }
                    }
                } finally {
                    onLoadingChange(false)
                }
            }
        }
    }
}

private fun requestPasswordFocusSafely(focusRequester: FocusRequester) {
    val _ = runCatching { focusRequester.requestFocus() }
}

private fun autoLoginFromOfflineHub(
    host: ViewerHost,
    residentName: String,
    startLocationUri: String,
    outcome: OfflineHubConnectOutcome,
    rememberMe: Boolean,
    savePassword: Boolean,
) {
    host.login(
        outcome.targetGrid,
        residentName,
        outcome.resolvedPassword,
        rememberMe,
        startLocationUri,
        "",
        savePassword,
        outcome.effectiveTos,
    )
}

private fun formatBiometricUnlockErrorMessage(
    context: android.content.Context,
    outcome: BiometricUnlockOutcome,
    errorCode: Int?,
): String? = when (outcome) {
    BiometricUnlockOutcome.UNLOCKED -> null

    BiometricUnlockOutcome.NOT_FOUND ->
        context.getString(R.string.shell_login_biometric_not_found)

    BiometricUnlockOutcome.CANCELLED ->
        context.getString(R.string.shell_login_biometric_cancelled)

    BiometricUnlockOutcome.UNAVAILABLE ->
        context.getString(R.string.shell_login_biometric_unavailable)

    // Vendor errString is unlocalized system text; show the localized
    // reason category for the error code instead (c726 audit item 4).
    BiometricUnlockOutcome.FAILED -> context.getString(
        R.string.shell_login_biometric_failed,
        context.getString(
            when (BiometricGatePolicy.failureReasonFor(errorCode)) {
                BiometricUnlockFailureReason.LOCKOUT ->
                    R.string.shell_login_biometric_failed_lockout

                BiometricUnlockFailureReason.TIMEOUT ->
                    R.string.shell_login_biometric_failed_timeout

                BiometricUnlockFailureReason.HARDWARE_UNAVAILABLE ->
                    R.string.shell_login_biometric_failed_hardware

                BiometricUnlockFailureReason.GENERIC ->
                    R.string.shell_login_biometric_failed_generic
            },
        ),
    )
}

private fun launchSavedAccountUnlock(
    prefs: Prefs,
    context: android.content.Context,
    biometricAccountUnlockEnabled: Boolean,
    targetGridKey: String,
    targetName: String,
    onOutcome: (BiometricUnlockOutcome, Int?) -> Unit,
    onUnlocked: (targetKey: String, storedPassword: String) -> Unit,
) {
    val targetKey = "$targetGridKey|$targetName"
    val hasStored = prefs.hasSavedPassword(targetGridKey, targetName)
    val decision = BiometricGatePolicy.evaluateSavedAccountGate(
        enabled = biometricAccountUnlockEnabled,
        hasSavedCredential = hasStored,
        capability = BiometricGate.capability(context),
    )
    when (decision) {
        is GateDecision.FallbackUnavailable -> onOutcome(BiometricUnlockOutcome.UNAVAILABLE, null)

        GateDecision.AllowDirectly -> {
            val stored = prefs.savedPassword(targetGridKey, targetName)
            if (stored.isNotEmpty()) {
                onUnlocked(targetKey, stored)
            } else if (hasStored) {
                onOutcome(BiometricUnlockOutcome.NOT_FOUND, null)
            }
        }

        GateDecision.RequirePrompt -> {
            BiometricGate.authenticate(
                context = context,
                title = context.getString(R.string.shell_login_biometric_title),
                subtitle = context.getString(R.string.shell_login_biometric_subtitle, targetName),
            ) { authResult ->
                val stored = prefs.savedPassword(targetGridKey, targetName)
                val outcome = BiometricUnlockFeedbackPolicy.outcomeFor(
                    authResult,
                    storedPasswordFound = stored.isNotEmpty(),
                )
                if (outcome == BiometricUnlockOutcome.UNLOCKED) {
                    onUnlocked(targetKey, stored)
                } else {
                    onOutcome(
                        outcome,
                        (authResult as? BiometricAuthResult.Failed)?.errorCode,
                    )
                }
            }
        }
    }
}

private data class StartupOverlayBackTransition(
    val nextOverlay: StartupOverlay,
    val clearOpenedDiagnosticsDirectly: Boolean = false,
    val clearOpenedFromDeveloperSettings: Boolean = false,
)

private fun resolveStartupOverlayBackTransition(
    current: StartupOverlay,
    openedDiagnosticsDirectly: Boolean,
    openedFromDeveloperSettings: Boolean,
): StartupOverlayBackTransition = when (current) {
    StartupOverlay.DIAGNOSTICS -> when {
        openedDiagnosticsDirectly -> StartupOverlayBackTransition(
            nextOverlay = StartupOverlay.NONE,
            clearOpenedDiagnosticsDirectly = true,
        )

        openedFromDeveloperSettings -> StartupOverlayBackTransition(
            nextOverlay = StartupOverlay.DEVELOPER_SETTINGS,
            clearOpenedFromDeveloperSettings = true,
        )

        else -> StartupOverlayBackTransition(StartupOverlay.SETTINGS)
    }

    StartupOverlay.MCP_AGENT -> if (openedFromDeveloperSettings) {
        StartupOverlayBackTransition(
            nextOverlay = StartupOverlay.DEVELOPER_SETTINGS,
            clearOpenedFromDeveloperSettings = true,
        )
    } else {
        StartupOverlayBackTransition(StartupOverlay.NONE)
    }

    StartupOverlay.CONTROLS, StartupOverlay.DEVELOPER_SETTINGS -> StartupOverlayBackTransition(StartupOverlay.SETTINGS)

    StartupOverlay.SOUND, StartupOverlay.SETTINGS, StartupOverlay.OFFLINE_HUB -> StartupOverlayBackTransition(StartupOverlay.NONE)

    StartupOverlay.NONE -> StartupOverlayBackTransition(StartupOverlay.NONE)
}

@Composable
private fun LoginResponsiveLayout(
    host: ViewerHost,
    grid: Grid,
    selectedDest: SlurlDestination?,
    paletteKey: String,
    layoutKey: String,
    appLanguageTag: String,
    compactPane: CompactLoginPane,
    savedReports: List<BugReport>,
    loginFormCard: @Composable (Modifier) -> Unit,
    onOpenLanguagePicker: () -> Unit,
    onOpenSound: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenSettings: () -> Unit,
    onCompactPaneChange: (CompactLoginPane) -> Unit,
    onSelectSplashDestination: (SlurlDestination, Boolean) -> Unit,
    onClearSplashDestination: () -> Unit,
    onOpenCrashDiagnostics: () -> Unit,
) {
    val layout = LocalLinkpointLayout.current
    val crtEnabled = LocalCrtEffectsEnabled.current
    val cs = MaterialTheme.colorScheme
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
                .padding(horizontal = 20.dp, vertical = 14.dp)
                .testTag("login_scroll_container"),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Startup top bar: Master audio mute first (WCAG 1.4.2 / G170) + Sound mixer + Appearance + Settings.
            // Measure fixed chips at their natural single-line width first; let the longer
            // layout/palette chip absorb remaining space (or wrap cleanly via FlowRow on narrow screens / large font scales).
            LoginTopBar(
                host = host,
                wideLayout = wideLayout,
                wrapTopBar = wrapTopBar,
                paletteKey = paletteKey,
                layoutKey = layoutKey,
                appLanguageTag = appLanguageTag,
                onOpenLanguagePicker = onOpenLanguagePicker,
                onOpenSound = onOpenSound,
                onOpenAppearance = onOpenAppearance,
                onOpenSettings = onOpenSettings,
            )

            Spacer(Modifier.height(12.dp))

            PostCrashLoginBanner(
                host = host,
                modifier = Modifier
                    .widthIn(max = if (wideLayout) 1100.dp else 520.dp)
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
            )

            val supportsGridSplash = grid.kind != DestinationKind.LINKPOINT_WORLD
            LaunchedEffect(supportsGridSplash) {
                if (!supportsGridSplash) {
                    onCompactPaneChange(CompactLoginPane.SIGN_IN)
                }
            }

            if (wideLayout) {
                if (supportsGridSplash) {
                    Row(
                        modifier = Modifier.widthIn(max = 1100.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
                        verticalAlignment = Alignment.Top,
                    ) {
                        loginFormCard(Modifier.weight(0.95f))
                        GridSplashPanel(
                            host = host,
                            grid = grid,
                            selectedDestination = selectedDest,
                            onSelectDestination = { dest -> onSelectSplashDestination(dest, false) },
                            onClearDestination = onClearSplashDestination,
                            modifier = Modifier.weight(1.05f),
                        )
                    }
                } else {
                    loginFormCard(Modifier.widthIn(max = 520.dp).fillMaxWidth())
                }
            } else if (!supportsGridSplash) {
                loginFormCard(Modifier.widthIn(max = 520.dp).fillMaxWidth())
            } else {
                // Compact phones: clean switch between Sign In and live Grid Splash / Destinations
                Row(
                    modifier = Modifier
                        .widthIn(max = 520.dp)
                        .fillMaxWidth()
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                ) {
                    ThemedHudChip(
                        label = stringResource(R.string.shell_login_tab_sign_in),
                        icon = Icons.AutoMirrored.Filled.Login,
                        selected = compactPane == CompactLoginPane.SIGN_IN,
                        role = Role.Tab,
                        onClick = { onCompactPaneChange(CompactLoginPane.SIGN_IN) },
                        modifier = Modifier.weight(1f).testTag("login_pane_signin"),
                    )
                    ThemedHudChip(
                        label = stringResource(R.string.shell_login_tab_splash_destinations),
                        icon = Icons.Filled.Explore,
                        selected = compactPane == CompactLoginPane.SPLASH,
                        role = Role.Tab,
                        accent = cs.secondary,
                        onClick = { onCompactPaneChange(CompactLoginPane.SPLASH) },
                        modifier = Modifier.weight(1f).testTag("login_pane_splash"),
                    )
                }
                Spacer(Modifier.height(10.dp))

                if (compactPane == CompactLoginPane.SIGN_IN) {
                    loginFormCard(Modifier.widthIn(max = 520.dp).fillMaxWidth())
                } else {
                    GridSplashPanel(
                        host = host,
                        grid = grid,
                        selectedDestination = selectedDest,
                        onSelectDestination = { dest -> onSelectSplashDestination(dest, true) },
                        onClearDestination = onClearSplashDestination,
                        modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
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
                    onClick = onOpenCrashDiagnostics,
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
}

private data class OfflineHubConnectOutcome(
    val switchingAccount: Boolean,
    val selectedFavoriteName: String?,
    val customStartMode: Boolean,
    val customStartInput: String,
    val clearPasswordForBiometric: Boolean,
    val resolvedPassword: String,
    val canAutoLogin: Boolean,
    val targetGrid: Grid,
    val effectiveTos: Boolean,
)

private fun computeOfflineHubConnectOutcome(
    prefs: Prefs,
    context: android.content.Context,
    customGrids: List<Grid>,
    currentGridKey: String,
    currentName: String,
    currentPassword: String,
    biometricAccountUnlockEnabled: Boolean,
    unlockedAccountKey: String?,
    working: Boolean,
    ui: LoginUi,
    account: OfflineHubAccountOption,
    item: OfflineLandmarkItem,
): OfflineHubConnectOutcome {
    val targetGrid = Grid.byKey(account.gridKey, customGrids)
    val targetAccountKey = "${account.gridKey}|${account.residentName}"
    val switchingAccount = !currentGridKey.equals(account.gridKey, ignoreCase = true) ||
        !currentName.equals(account.residentName, ignoreCase = true)
    val targetFavorites = LoginStartSelectorLogic.buildFavoriteOptions(
        prefs.loadCachedFavoriteLandmarks(account.gridKey, account.residentName),
    )
    val targetRecents = LoginStartSelectorLogic.buildRecentOptions(
        prefs.loadRecentTeleportLocations(account.gridKey),
    )
    val matchedFav = LoginStartSelectorLogic.matchFavorite(item.startLocationUri, targetFavorites)
    val matchedRecent = LoginStartSelectorLogic.matchRecent(item.startLocationUri, targetRecents)
    val selectedFavName = if (item.isFavorite) matchedFav?.title ?: item.title else null
    val customMode = matchedFav == null && matchedRecent == null
    val customInput = if (customMode) item.destination.toCoordinatePath() else ""
    val hasStoredCred = prefs.hasSavedPassword(targetGrid.key, account.residentName)
    val gateDecision = BiometricGatePolicy.evaluateSavedAccountGate(
        enabled = biometricAccountUnlockEnabled,
        hasSavedCredential = hasStoredCred,
        capability = BiometricGate.capability(context),
    )
    val alreadyUnlocked = unlockedAccountKey == targetAccountKey
    val effectiveTos = !LoginMfaUiLogic.requiresTermsAcceptance(targetGrid.key) ||
        prefs.tosAccepted(targetGrid.key)
    val needsBiometricPrompt = gateDecision.blocksCredentialRelease && !alreadyUnlocked
    val resolvedPassword = when {
        needsBiometricPrompt -> ""
        hasStoredCred -> prefs.savedPassword(targetGrid.key, account.residentName)
        !switchingAccount -> currentPassword
        else -> ""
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
    return OfflineHubConnectOutcome(
        switchingAccount = switchingAccount,
        selectedFavoriteName = selectedFavName,
        customStartMode = customMode,
        customStartInput = customInput,
        clearPasswordForBiometric = needsBiometricPrompt,
        resolvedPassword = resolvedPassword,
        canAutoLogin = canAutoLogin,
        targetGrid = targetGrid,
        effectiveTos = effectiveTos,
    )
}

private data class SavedAccountSelectionOutcome(
    val selectedDest: SlurlDestination?,
    val selectedFavoriteName: String?,
    val customStartMode: Boolean,
    val customStartInput: String,
    val requireBiometricPrompt: Boolean,
)

private fun computeSavedAccountSelectionOutcome(
    prefs: Prefs,
    context: android.content.Context,
    biometricAccountUnlockEnabled: Boolean,
    unlockedAccountKey: String?,
    account: SavedAccountProfile,
): SavedAccountSelectionOutcome {
    val selectedDest: SlurlDestination?
    val selectedFavoriteName: String?
    val customStartMode: Boolean
    val customStartInput: String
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
            parsed?.toCoordinatePath() ?: account.startLocation.removePrefix("uri:").replace('&', '/')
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
        hasSavedCredential = prefs.hasSavedPassword(account.gridKey, account.residentName),
        capability = BiometricGate.capability(context),
    )
    return SavedAccountSelectionOutcome(
        selectedDest = selectedDest,
        selectedFavoriteName = selectedFavoriteName,
        customStartMode = customStartMode,
        customStartInput = customStartInput,
        requireBiometricPrompt = chipGateDecision.blocksCredentialRelease && unlockedAccountKey != accountKey,
    )
}

private data class LoginFormViewState(
    val grid: Grid,
    val gridKey: String,
    val presetGrids: List<Grid>,
    val customGrids: List<Grid>,
    val savedAccounts: List<SavedAccountProfile>,
    val name: String,
    val password: String,
    val passwordVisible: Boolean,
    val passwordOptional: Boolean,
    val passwordEditedManually: Boolean,
    val rememberMe: Boolean,
    val savePassword: Boolean,
    val mfa: String,
    val tosAccepted: Boolean,
    val working: Boolean,
    val ui: LoginUi,
    val localGridStatus: LocalGridStatus,
    val pendingInboundUpload: PendingInboundUpload?,
    val pendingInboundTextShare: PendingInboundTextShare?,
    val pendingShortcutAction: PendingShortcutAction?,
    val autoReconnectState: AutoReconnectState,
    val disconnectNotice: DisconnectNotice?,
    val hasRetainedDisconnectChat: Boolean,
    val showDisconnectChatSheet: Boolean,
    val menu: Boolean,
    val start: String,
    val customStartMode: Boolean,
    val customStartInput: String,
    val selectedDest: SlurlDestination?,
    val selectedFavoriteName: String?,
    val favoriteOptions: List<LoginStartOption>,
    val recentOptions: List<LoginStartOption>,
    val startMenu: Boolean,
    val credentialManagerLoading: Boolean,
    val hasSavedPasswordForAccount: Boolean,
    val unlockedAccountKey: String?,
    val biometricAccountUnlockEnabled: Boolean,
    val biometricUnlockError: String?,
    val biometricUnlockFeedback: BiometricUnlockFeedback?,
    val biometricUnlockToken: Long,
    val biometricUnlockAnnounce: Boolean,
    val passwordFocusRequester: FocusRequester,
    val hasOfflineData: Boolean,
)

private class LoginFormCallbacks(
    val onShowDisconnectChatSheetChange: (Boolean) -> Unit,
    val onSelectAccount: (SavedAccountProfile, Boolean) -> Unit,
    val onRequestRemoveAccount: (SavedAccountProfile, String) -> Unit,
    val onMenuChange: (Boolean) -> Unit,
    val onSelectGrid: (String) -> Unit,
    val onDeleteCustomGrid: (String) -> Unit,
    val onRequestAddCustomGrid: () -> Unit,
    val onNameChange: (String) -> Unit,
    val onPasswordChange: (String) -> Unit,
    val onBeforeSubmitLogin: () -> Unit,
    val onTogglePasswordVisible: () -> Unit,
    val onMfaChange: (String) -> Unit,
    val onRequestCredentialManager: (Boolean) -> Unit,
    val onRequestBiometricUnlock: (String, String) -> Unit,
    val onStartMenuChange: (Boolean) -> Unit,
    val onSelectPresetStart: (String) -> Unit,
    val onSelectFavorite: (LoginStartOption) -> Unit,
    val onSelectRecent: (LoginStartOption) -> Unit,
    val onSelectCustomMode: () -> Unit,
    val onCustomStartInputChange: (String) -> Unit,
    val onApplyScannedSlurl: (SlurlDestination?, String) -> Unit,
    val onConfirmScannedLocalRegion: (PairingPayload.LocalRegion) -> Unit,
    val onRememberMeChange: (Boolean) -> Unit,
    val onSavePasswordChange: (Boolean) -> Unit,
    val onClearSavedPassword: () -> Unit,
    val onTosAcceptedChange: (Boolean) -> Unit,
    val onOpenOfflineHub: () -> Unit,
)

@Composable
private fun LoginFormCard(
    host: ViewerHost,
    state: LoginFormViewState,
    callbacks: LoginFormCallbacks,
    modifier: Modifier = Modifier,
) {
    val layout = LocalLinkpointLayout.current
    val cs = MaterialTheme.colorScheme
    LoginFormCardContainer(modifier = modifier) {
        val brandHeader = if (layout.uppercaseHeaders) "LINKPOINT" else "Linkpoint"
        LoginBrandHeader(brandHeader = brandHeader)

        val requiresTos = LoginMfaUiLogic.requiresTermsAcceptance(state.grid.key)
        val effectiveTosAccepted = !requiresTos || state.tosAccepted

        LoginStatusBanners(
            host = host,
            grid = state.grid,
            name = state.name,
            password = state.password,
            passwordOptional = state.passwordOptional,
            passwordEditedManually = state.passwordEditedManually,
            rememberMe = state.rememberMe,
            savePassword = state.savePassword,
            mfa = state.mfa,
            effectiveTosAccepted = effectiveTosAccepted,
            working = state.working,
            pendingInboundUpload = state.pendingInboundUpload,
            pendingInboundTextShare = state.pendingInboundTextShare,
            pendingShortcutAction = state.pendingShortcutAction,
            autoReconnectState = state.autoReconnectState,
            disconnectNotice = state.disconnectNotice,
            hasRetainedDisconnectChat = state.hasRetainedDisconnectChat,
            showDisconnectChatSheet = state.showDisconnectChatSheet,
            onShowDisconnectChatSheetChange = callbacks.onShowDisconnectChatSheetChange,
        )

        LoginSavedAccountsSection(
            savedAccounts = state.savedAccounts,
            customGrids = state.customGrids,
            gridKey = state.gridKey,
            name = state.name,
            working = state.working,
            onSelectAccount = callbacks.onSelectAccount,
            onRequestRemoveAccount = callbacks.onRequestRemoveAccount,
        )

        LoginGridSelectorField(
            grid = state.grid,
            presetGrids = state.presetGrids,
            customGrids = state.customGrids,
            menu = state.menu,
            onMenuChange = callbacks.onMenuChange,
            onSelectGrid = callbacks.onSelectGrid,
            onDeleteCustomGrid = callbacks.onDeleteCustomGrid,
            onRequestAddCustomGrid = callbacks.onRequestAddCustomGrid,
        )

        val grid = state.grid
        if (grid.kind == DestinationKind.LINKPOINT_WORLD) {
            // Manifold world: display name + Enter. No password, MFA,
            // splash or ToS — those are SL-login-only, and federated
            // identity/cache stay segregated from SL credentials/cache.
            ThemedTextField(
                value = state.name,
                onValueChange = callbacks.onNameChange,
                label = { Text(stringResource(R.string.shell_login_world_display_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("world_display_name_input"),
            )
            Text(
                stringResource(R.string.shell_login_world_offline_planet_desc, state.grid.worldSeed),
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
            )
            ThemedButton(
                onClick = { host.enterWorld(state.grid, state.name) },
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("world_enter_button"),
            ) {
                Text(stringResource(R.string.shell_login_world_enter))
            }
        } else {
            val needsMfa = state.ui as? LoginUi.NeedsMfa
            val showMfaField = LoginMfaUiLogic.shouldShowMfaField(state.ui, state.grid.key, state.mfa)
            val submitBlocker = LoginMfaUiLogic.submitBlockerReason(
                ui = state.ui,
                gridLabel = state.grid.label,
                name = state.name,
                password = state.password,
                tosAccepted = state.tosAccepted,
                customStartMode = state.customStartMode,
                hasSelectedDestination = state.selectedDest != null,
                mfaInput = state.mfa,
                requiresTos = requiresTos,
                passwordOptional = state.passwordOptional,
            )
            val canSubmit = submitBlocker == null
            val submitLogin = {
                callbacks.onBeforeSubmitLogin()
                host.login(
                    state.grid,
                    state.name,
                    state.password,
                    state.rememberMe,
                    state.start,
                    state.mfa,
                    state.savePassword,
                    effectiveTosAccepted,
                    passwordEditedManually = state.passwordEditedManually,
                )
            }

            LoginCredentialsFieldsSection(
                gridKey = state.gridKey,
                name = state.name,
                onNameChange = callbacks.onNameChange,
                password = state.password,
                onPasswordChange = callbacks.onPasswordChange,
                passwordVisible = state.passwordVisible,
                onTogglePasswordVisible = callbacks.onTogglePasswordVisible,
                passwordOptional = state.passwordOptional,
                working = state.working,
                credentialManagerLoading = state.credentialManagerLoading,
                hasSavedPasswordForAccount = state.hasSavedPasswordForAccount,
                unlockedAccountKey = state.unlockedAccountKey,
                biometricAccountUnlockEnabled = state.biometricAccountUnlockEnabled,
                biometricUnlockError = state.biometricUnlockError,
                biometricUnlockFeedback = state.biometricUnlockFeedback,
                biometricUnlockToken = state.biometricUnlockToken,
                biometricUnlockAnnounce = state.biometricUnlockAnnounce,
                passwordFocusRequester = state.passwordFocusRequester,
                needsMfa = needsMfa,
                showMfaField = showMfaField,
                mfa = state.mfa,
                onMfaChange = callbacks.onMfaChange,
                canSubmit = canSubmit,
                onSubmitLogin = submitLogin,
                onRequestCredentialManager = callbacks.onRequestCredentialManager,
                onRequestBiometricUnlock = callbacks.onRequestBiometricUnlock,
            )

            LoginStartLocationSection(
                host = host,
                start = state.start,
                customStartMode = state.customStartMode,
                customStartInput = state.customStartInput,
                selectedDest = state.selectedDest,
                selectedFavoriteName = state.selectedFavoriteName,
                favoriteOptions = state.favoriteOptions,
                recentOptions = state.recentOptions,
                startMenu = state.startMenu,
                working = state.working,
                onStartMenuChange = callbacks.onStartMenuChange,
                onSelectPresetStart = callbacks.onSelectPresetStart,
                onSelectFavorite = callbacks.onSelectFavorite,
                onSelectRecent = callbacks.onSelectRecent,
                onSelectCustomMode = callbacks.onSelectCustomMode,
                onCustomStartInputChange = callbacks.onCustomStartInputChange,
                onApplyScannedSlurl = callbacks.onApplyScannedSlurl,
                onConfirmScannedLocalRegion = callbacks.onConfirmScannedLocalRegion,
            )

            LoginRememberAndTosSection(
                grid = state.grid,
                working = state.working,
                rememberMe = state.rememberMe,
                onRememberMeChange = callbacks.onRememberMeChange,
                savePassword = state.savePassword,
                onSavePasswordChange = callbacks.onSavePasswordChange,
                hasSavedPasswordForAccount = state.hasSavedPasswordForAccount,
                onClearSavedPassword = callbacks.onClearSavedPassword,
                requiresTos = requiresTos,
                tosAccepted = state.tosAccepted,
                onTosAcceptedChange = callbacks.onTosAcceptedChange,
                localGridStatus = state.localGridStatus,
            )

            LoginSubmitAndFooterSection(
                host = host,
                grid = state.grid,
                ui = state.ui,
                needsMfa = needsMfa,
                working = state.working,
                canSubmit = canSubmit,
                submitBlocker = submitBlocker,
                hasOfflineData = state.hasOfflineData,
                savePassword = state.savePassword,
                onSubmitLogin = submitLogin,
                onOpenOfflineHub = callbacks.onOpenOfflineHub,
            )
        }
    }
}

@Composable
private fun rememberHasOfflineCompanionData(
    host: ViewerHost,
    prefs: Prefs,
    savedAccounts: List<SavedAccountProfile>,
    gridKey: String,
    name: String,
    customGrids: List<Grid>,
    cachedFavoritesRevision: Long,
    hostRecentTeleports: List<TeleportHistoryEntry>,
    outfitThumbnailRevision: Long,
): Boolean {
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
    val outboxRevision by host.offlineOutboxStore.revision.collectAsState()
    val journalRevision by host.snapshotJournalStore.revision.collectAsState()
    val hasOfflineData by produceState(
        initialValue = false,
        keys = arrayOf(
            offlineAccountCandidates,
            cachedFavoritesRevision,
            hostRecentTeleports,
            outfitThumbnailRevision,
            outboxRevision,
            journalRevision,
        ),
    ) {
        value = withContext(Dispatchers.IO) {
            OfflineCompanionHubLogic.hasAnyOfflineData(
                accounts = offlineAccountCandidates,
                prefs = prefs,
                chatLogStore = host.chatLogStore,
                outfitLookbookStore = host.outfitLookbookStore,
                offlineOutboxStore = host.offlineOutboxStore,
                snapshotJournalStore = host.snapshotJournalStore,
            )
        }
    }
    return hasOfflineData
}

@Composable
private fun rememberStartupOverlayBackNavigation(
    startupOverlay: StartupOverlay,
    openedDiagnosticsDirectly: Boolean,
    openedFromDeveloperSettings: Boolean,
    onClearOpenedDiagnosticsDirectly: () -> Unit,
    onClearOpenedFromDeveloperSettings: () -> Unit,
    onOverlayChange: (StartupOverlay) -> Unit,
): () -> Unit {
    val performUiAudio = rememberUiAudioPerformer()
    var lastAuditedStartupOverlay by rememberSaveable { mutableStateOf(startupOverlay) }
    var skipNextStartupOverlayOpenCue by remember { mutableStateOf(false) }
    LaunchedEffect(startupOverlay) {
        if (startupOverlay != lastAuditedStartupOverlay) {
            lastAuditedStartupOverlay = startupOverlay
            if (startupOverlay != StartupOverlay.NONE) {
                if (skipNextStartupOverlayOpenCue) {
                    skipNextStartupOverlayOpenCue = false
                } else {
                    performUiAudio(UiInteractionSound.DRAWER_OPEN)
                }
            } else {
                skipNextStartupOverlayOpenCue = false
            }
        }
    }
    return {
        val transition = resolveStartupOverlayBackTransition(
            current = startupOverlay,
            openedDiagnosticsDirectly = openedDiagnosticsDirectly,
            openedFromDeveloperSettings = openedFromDeveloperSettings,
        )
        if (transition.clearOpenedDiagnosticsDirectly) onClearOpenedDiagnosticsDirectly()
        if (transition.clearOpenedFromDeveloperSettings) onClearOpenedFromDeveloperSettings()
        if (transition.nextOverlay != startupOverlay) {
            performUiAudio(UiInteractionSound.DRAWER_CLOSE)
            if (transition.nextOverlay != StartupOverlay.NONE) {
                skipNextStartupOverlayOpenCue = true
            }
            onOverlayChange(transition.nextOverlay)
        }
    }
}

private fun performSavedAccountRemoval(
    host: ViewerHost,
    prefs: Prefs,
    profile: SavedAccountProfile,
    state: LoginSavedAccountFormState,
): LoginSavedAccountFormState {
    host.removeSavedAccount(profile)
    val removal = LoginSavedAccountRemovalLogic.applyRemoval(
        state = state,
        removedProfile = profile,
        prefsGridKey = prefs.gridKey,
        prefsRememberedName = prefs.rememberedName,
    )
    if (removal.shouldClearRememberedName) {
        prefs.rememberedName = ""
    }
    if (removal.shouldClearLoginFormDraft) {
        host.clearLoginFormDraft()
    }
    if (removal.shouldClearLoginPrompt) {
        host.clearLoginPrompt()
    }
    return removal.formState
}

private data class AccountSyncUpdate(
    val accountKey: String,
    val unlockedAccountKey: String?,
    val credentialManagerFilledAccountKey: String?,
    val hasSavedPasswordForAccount: Boolean,
    val password: String,
    val passwordEditedManually: Boolean,
    val mfa: String,
    val start: String,
    val selectedFavoriteName: String?,
    val selectedDest: SlurlDestination?,
    val clearBiometricError: Boolean,
)

private fun computeAccountSyncUpdate(
    host: ViewerHost,
    prefs: Prefs,
    context: android.content.Context,
    gridKey: String,
    name: String,
    lastAccountKey: String,
    biometricAccountUnlockEnabled: Boolean,
    unlockedAccountKey: String?,
    credentialManagerFilledAccountKey: String?,
    password: String,
    passwordEditedManually: Boolean,
    mfa: String,
    customStartMode: Boolean,
    start: String,
    selectedFavoriteName: String?,
    selectedDest: SlurlDestination?,
    favoriteOptions: List<LoginStartOption>,
    recentOptions: List<LoginStartOption>,
): AccountSyncUpdate {
    val currentAccountKey = "$gridKey|$name"
    val accountChanged = lastAccountKey != currentAccountKey
    var nextUnlocked = unlockedAccountKey
    var nextCredFilled = credentialManagerFilledAccountKey
    if (accountChanged) {
        host.clearLoginFormDraft()
        if (nextUnlocked != currentAccountKey) nextUnlocked = null
        if (nextCredFilled != currentAccountKey) nextCredFilled = null
    }
    var hasStored = prefs.hasSavedPassword(gridKey, name)
    var nextPassword = password
    var nextEdited = passwordEditedManually
    val decision = BiometricGatePolicy.evaluateSavedAccountGate(
        enabled = biometricAccountUnlockEnabled,
        hasSavedCredential = hasStored,
        capability = BiometricGate.capability(context),
    )
    if (nextCredFilled != currentAccountKey) {
        if (hasStored) {
            if (decision.blocksCredentialRelease && nextUnlocked != currentAccountKey) {
                if (!nextEdited) nextPassword = ""
            } else {
                val stored = prefs.savedPassword(gridKey, name)
                hasStored = stored.isNotEmpty()
                if (!nextEdited) {
                    if (stored.isNotEmpty()) {
                        nextPassword = stored
                        nextEdited = false
                    } else {
                        nextPassword = ""
                    }
                }
            }
        } else if (!nextEdited) {
            nextPassword = ""
        }
    }
    var nextMfa = mfa
    var nextStart = start
    var nextFavName = selectedFavoriteName
    var nextDest = selectedDest
    if (accountChanged) {
        nextMfa = ""
        if (!customStartMode && nextStart.startsWith("uri:", ignoreCase = true)) {
            val matchedFav = LoginStartSelectorLogic.matchFavorite(nextStart, favoriteOptions)
            if (matchedFav != null) {
                nextFavName = matchedFav.title
            } else {
                nextFavName = null
                if (LoginStartSelectorLogic.matchRecent(nextStart, recentOptions) == null) {
                    nextStart = "last"
                    nextDest = null
                }
            }
        }
        host.clearLoginPrompt()
    }
    return AccountSyncUpdate(
        accountKey = currentAccountKey,
        unlockedAccountKey = nextUnlocked,
        credentialManagerFilledAccountKey = nextCredFilled,
        hasSavedPasswordForAccount = hasStored,
        password = nextPassword,
        passwordEditedManually = nextEdited,
        mfa = nextMfa,
        start = nextStart,
        selectedFavoriteName = nextFavName,
        selectedDest = nextDest,
        clearBiometricError = accountChanged,
    )
}

@Composable
private fun LoginHandoffBanner(
    host: ViewerHost,
) {
    val handoff by host.pendingHandoffSession.collectAsState()
    val localHandoffReleaseEnabled by host.localHandoffReleaseEnabled.collectAsState()
    val active = handoff ?: return
    val cs = MaterialTheme.colorScheme
    val handoffText = when {
        active.hasLocalReleaseToken && localHandoffReleaseEnabled ->
            stringResource(R.string.shell_login_handoff_banner_local)

        !active.regionName.isNullOrBlank() ->
            stringResource(R.string.shell_login_handoff_banner_region, active.regionName, active.tab)

        else ->
            stringResource(R.string.shell_login_handoff_banner_tab, active.tab)
    }
    val handoffColors = cs.opaqueContainerColors(ContainerTone.PRIMARY)
    Surface(
        shape = LocalLinkpointLook.current.cardShape,
        color = handoffColors.container,
        contentColor = handoffColors.content,
        border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.4f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("login_handoff_banner"),
    ) {
        Row(
            modifier = Modifier.padding(LocalLinkpointLook.current.densityTokens.cardPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            Icon(
                imageVector = Icons.Filled.Info,
                contentDescription = null,
                tint = handoffColors.content,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = handoffText,
                style = MaterialTheme.typography.bodySmall,
                color = handoffColors.content,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LoginFailedErrorCard(
    failed: LoginUi.Failed,
    grid: Grid,
    host: ViewerHost,
    passwordUrl: String?,
    helpUrl: String?,
    working: Boolean,
    canSubmit: Boolean,
    onRetry: () -> Unit,
    onOpenUri: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val pendingHandoff by host.pendingHandoffSession.collectAsState()
    val showResetInError = LoginRecoveryUiLogic.shouldShowResetPassword(failed, grid)
    val showHelpInError = LoginRecoveryUiLogic.shouldShowHelpInError(failed, grid)
    val showAlreadyLoggedInRetry = LoginRecoveryUiLogic.shouldShowAlreadyLoggedInRetry(failed)
    val errorColors = cs.opaqueContainerColors(ContainerTone.ERROR)
    Surface(
        shape = LocalLinkpointLook.current.cardShape,
        color = errorColors.container,
        contentColor = errorColors.content,
        border = BorderStroke(1.dp, cs.error.copy(alpha = 0.4f)),
        modifier = Modifier
            .fillMaxWidth()
            .linkpointAssertiveAlert()
            .testTag("login_error_alert"),
    ) {
        Column(
            modifier = Modifier.padding(LocalLinkpointLook.current.densityTokens.cardPadding),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            ) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = errorColors.content,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(20.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = failed.typedReason?.formatLocalized() ?: failed.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = errorColors.content,
                    )
                    if (showAlreadyLoggedInRetry && pendingHandoff?.guidedFallbackActive == true) {
                        Text(
                            text = stringResource(R.string.shell_login_already_logged_in_handoff_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onErrorContainer,
                            modifier = Modifier.testTag("login_already_logged_in_handoff_hint"),
                        )
                    }
                }
            }
            if (showAlreadyLoggedInRetry || showResetInError || showHelpInError) {
                FlowRow(
                    modifier = Modifier.padding(start = 26.dp),
                    horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (showAlreadyLoggedInRetry) {
                        ThemedButton(
                            onClick = { if (canSubmit) onRetry() },
                            enabled = !working && canSubmit,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("login_already_logged_in_retry_button"),
                            variant = ThemedButtonVariant.TONAL,
                        ) {
                            Text(stringResource(R.string.shell_login_already_logged_in_retry))
                        }
                    }
                    if (showResetInError && passwordUrl != null) {
                        ThemedButton(
                            onClick = { onOpenUri(passwordUrl) },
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
                            onClick = { onOpenUri(helpUrl) },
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

@Composable
private fun LoginCardShell(
    layout: app.linkpoint.viewer.theme.LayoutPack,
    look: app.linkpoint.viewer.theme.ResolvedLook,
    glassEnabled: Boolean,
    modifier: Modifier = Modifier,
    formContent: @Composable ColumnScope.() -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    when (look.look.card) {
        CardStyle.FLAT -> {
            Column(
                modifier = modifier.padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
                content = formContent,
            )
        }

        CardStyle.RULE -> {
            Row(modifier = modifier.height(IntrinsicSize.Min)) {
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .fillMaxHeight()
                        .background(cs.primary),
                )
                Spacer(Modifier.width(12.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
                    content = formContent,
                )
            }
        }

        CardStyle.FROSTED -> {
            if (glassEnabled) {
                Box(
                    modifier = modifier.themedLiquidGlass(
                        cornerRadius = 28.dp,
                        alpha = 0.84f,
                        refractionStrength = 1.0f,
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(22.dp),
                        verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
                        content = formContent,
                    )
                }
            } else {
                Surface(
                    modifier = modifier,
                    shape = look.cardShape,
                    color = look.cardSurface.copy(alpha = 1f),
                    contentColor = look.cardContentColor,
                    border = look.cardBorder,
                    shadowElevation = look.cardElevation,
                ) {
                    Column(
                        modifier = Modifier.padding(22.dp),
                        verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
                        content = formContent,
                    )
                }
            }
        }

        CardStyle.GLOSS -> {
            val glossMod = if (glassEnabled) {
                modifier.frutigerAeroGloss(cornerRadius = 16.dp, tint = cs.surfaceContainerHigh)
            } else {
                modifier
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
                    verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
                    content = formContent,
                )
            }
        }

        CardStyle.BEVEL -> {
            val isSharp = LookResolver.isSharpBevel(layout) || layout.navChrome == NavChrome.WIN95_CLASSIC
            val bevelMod = if (isSharp) {
                modifier.bevel3DFrame(raised = true, thickness = 2.dp)
            } else {
                modifier
            }
            Surface(
                modifier = bevelMod,
                shape = look.cardShape,
                color = look.cardSurface,
                contentColor = look.cardContentColor,
                border = if (isSharp) null else look.cardBorder,
                shadowElevation = look.cardElevation,
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
                    content = formContent,
                )
            }
        }

        CardStyle.CRT -> {
            Surface(
                modifier = modifier,
                shape = look.cardShape,
                color = look.cardSurface,
                contentColor = look.cardContentColor,
                border = look.cardBorder,
                shadowElevation = look.cardElevation,
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
                    content = formContent,
                )
            }
        }

        CardStyle.BOX, CardStyle.SOFT, CardStyle.QUIET, CardStyle.CAP, CardStyle.TONAL, CardStyle.CHAMFER -> {
            val decoratedMod = when (layout.navChrome) {
                NavChrome.WINAMP_CLASSIC, NavChrome.WIN95_CLASSIC -> modifier.bevel3DFrame(raised = true, thickness = 2.dp)
                else -> modifier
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
                    verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
                    content = formContent,
                )
            }
        }
    }
}
