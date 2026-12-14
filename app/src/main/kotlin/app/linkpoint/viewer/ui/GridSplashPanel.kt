package app.linkpoint.viewer.ui

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.GridLiveInfo
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.crystal.CrystalLoader
import app.linkpoint.viewer.ui.crystal.CrystalLoaderVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

enum class GridSplashTab(val label: String) {
    SPLASH("Splash"),
    DESTINATIONS("Destinations"),
    INFO("Grid Info"),
}

/** Returns the first candidate URL that is a valid `https://` URL without userinfo, or empty string. */
internal fun selectHttpsSplashUrl(vararg candidates: String?): String = candidates.firstNotNullOfOrNull { raw ->
    raw?.let { LoginClient.sanitizeOptionalHttpsUrl(it) }?.takeIf { it.isNotEmpty() }
}.orEmpty()

/** Returns true when a WebView navigation target must be blocked (anything other than valid `https://`). */
internal fun shouldBlockSplashNavigation(target: String): Boolean = LoginClient.sanitizeOptionalHttpsUrl(target).isEmpty()

/**
 * Theme-matched startup Grid Splash, Destinations Guide & live Grid Info panel.
 * Tapping any `secondlife://`, `maps.secondlife.com/secondlife/`, or `hop://` SLurl inside
 * the Splash or Destinations guide calls [onSelectDestination] so Login's "Start at" location
 * automatically locks onto that region and coordinates.
 */
@Composable
fun GridSplashPanel(
    host: ViewerHost,
    grid: Grid,
    selectedDestination: SlurlDestination?,
    onSelectDestination: (SlurlDestination) -> Unit,
    onClearDestination: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var activeTab by rememberSaveable { mutableStateOf(GridSplashTab.SPLASH) }
    var openWebDialogTab by rememberSaveable { mutableStateOf<GridSplashTab?>(null) }
    var liveInfo by remember(grid.key) { mutableStateOf<GridLiveInfo?>(null) }
    var infoError by remember(grid.key) { mutableStateOf<String?>(null) }
    var loadingInfo by remember(grid.key) { mutableStateOf(false) }
    var refreshNonce by remember { mutableIntStateOf(0) }
    val cs = MaterialTheme.colorScheme

    LaunchedEffect(grid.key, refreshNonce) {
        loadingInfo = true
        infoError = null
        try {
            liveInfo = host.fetchGridLiveInfo(grid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            liveInfo = null
            infoError = e.message?.takeIf { it.isNotBlank() } ?: "Could not load live grid status."
        } finally {
            loadingInfo = false
        }
    }

    val splashTargetUrl = remember(grid, liveInfo) {
        selectHttpsSplashUrl(liveInfo?.welcomeUrl, grid.splashUrl, grid.destinationsUrl)
    }
    val destinationsTargetUrl = remember(grid) {
        selectHttpsSplashUrl(grid.destinationsUrl, grid.splashUrl)
    }

    ThemedToolPanel(
        title = grid.label,
        subtitle = liveInfo?.statusDescription ?: if (infoError != null) "Live status unavailable" else "Live Grid Splash & Destinations",
        modifier = modifier.testTag("grid_splash_panel"),
        headerActions = {
            IconButton(
                onClick = { refreshNonce++ },
                modifier = Modifier.testTag("grid_splash_refresh").minimumInteractiveComponentSize(),
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = "Refresh grid info", modifier = Modifier.size(18.dp))
            }
        },
    ) {
        ThemedFlowActionRow(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalSpacing = 6.dp,
            verticalSpacing = 6.dp,
        ) {
            ThemedHudChip(
                label = GridSplashTab.SPLASH.label,
                icon = Icons.Filled.Public,
                active = activeTab == GridSplashTab.SPLASH,
                selected = activeTab == GridSplashTab.SPLASH,
                role = Role.Tab,
                onClick = { activeTab = GridSplashTab.SPLASH },
                modifier = Modifier.testTag("grid_splash_tab_splash"),
            )
            ThemedHudChip(
                label = GridSplashTab.DESTINATIONS.label,
                icon = Icons.Filled.Explore,
                active = activeTab == GridSplashTab.DESTINATIONS,
                selected = activeTab == GridSplashTab.DESTINATIONS,
                role = Role.Tab,
                onClick = { activeTab = GridSplashTab.DESTINATIONS },
                modifier = Modifier.testTag("grid_splash_tab_destinations"),
            )
            ThemedHudChip(
                label = GridSplashTab.INFO.label,
                icon = Icons.Filled.Info,
                active = activeTab == GridSplashTab.INFO,
                selected = activeTab == GridSplashTab.INFO,
                role = Role.Tab,
                onClick = { activeTab = GridSplashTab.INFO },
                modifier = Modifier.testTag("grid_splash_tab_info"),
            )
        }

        if (selectedDestination != null) {
            Surface(
                color = cs.primaryContainer,
                contentColor = cs.onPrimaryContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.shell_grid_splash_start_destination_selected),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            selectedDestination.toDisplayLabel(),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    ThemedButton(onClick = onClearDestination, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.shell_bug_report_clear)) }
                }
            }
        }

        when (activeTab) {
            GridSplashTab.SPLASH -> {
                if (splashTargetUrl.isBlank()) {
                    Text(
                        stringResource(R.string.shell_grid_splash_this_grid_does_not_publish),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                } else {
                    Surface(
                        color = cs.surfaceContainerLow,
                        border = BorderStroke(1.dp, cs.outlineVariant),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                stringResource(R.string.shell_grid_splash_tap_any_destination_or_slurl),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                            Text(
                                text = splashTargetUrl,
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.primary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            ThemedButton(
                                onClick = { openWebDialogTab = GridSplashTab.SPLASH },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("grid_splash_open_button"),
                            ) {
                                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.shell_grid_splash_open_splash_page))
                            }
                        }
                    }
                }
            }

            GridSplashTab.DESTINATIONS -> {
                if (destinationsTargetUrl.isBlank()) {
                    Text(
                        stringResource(R.string.shell_grid_splash_no_destinations_guide_url_is, grid.label),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                } else {
                    Surface(
                        color = cs.surfaceContainerLow,
                        border = BorderStroke(1.dp, cs.outlineVariant),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                stringResource(R.string.shell_grid_splash_tap_visit_this_location_or),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                            Text(
                                text = destinationsTargetUrl,
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.primary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            ThemedButton(
                                onClick = { openWebDialogTab = GridSplashTab.DESTINATIONS },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("grid_destinations_open_button"),
                            ) {
                                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.shell_grid_splash_open_destinations_guide))
                            }
                        }
                    }
                }
            }

            GridSplashTab.INFO -> {
                GridInfoDetails(
                    grid = grid,
                    info = liveInfo,
                    error = infoError,
                    loading = loadingInfo,
                    onRefresh = { refreshNonce++ },
                )
            }
        }
    }

    openWebDialogTab?.let { dialogTab ->
        val targetUrl = if (dialogTab == GridSplashTab.SPLASH) splashTargetUrl else destinationsTargetUrl
        val dialogTitle = if (dialogTab == GridSplashTab.SPLASH) "${grid.label} · Splash" else "${grid.label} · Destinations"
        val webTag = if (dialogTab == GridSplashTab.SPLASH) "grid_splash_webview" else "grid_destinations_webview"
        val reloadPrefix = if (dialogTab == GridSplashTab.SPLASH) "splash" else "dest"
        Dialog(
            onDismissRequest = { openWebDialogTab = null },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            ThemedToolPanel(
                title = dialogTitle,
                subtitle = "Tap any SLurl link to select your start location",
                onClose = { openWebDialogTab = null },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(12.dp)
                    .testTag("grid_splash_web_dialog"),
            ) {
                SlurlWebView(
                    url = targetUrl,
                    reloadKey = "${grid.key}:$reloadPrefix:$refreshNonce",
                    onSlurlSelected = { dest ->
                        onSelectDestination(dest)
                        openWebDialogTab = null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .testTag(webTag),
                )
            }
        }
    }
}

@Composable
private fun GridInfoDetails(
    grid: Grid,
    info: GridLiveInfo?,
    error: String?,
    loading: Boolean,
    onRefresh: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (loading) {
            LinkpointLoadingState(
                layout = LinkpointLoadingLayout.Inline,
                label = stringResource(R.string.shell_grid_splash_querying_live_grid_status),
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.testTag("grid_info_loading_state"),
            )
        }
        ThemedSectionTitle("Live Grid Status")
        Surface(
            shape = MaterialTheme.shapes.small,
            color = cs.surfaceContainerHighest.copy(alpha = 0.6f),
            border = BorderStroke(1.dp, cs.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = info?.gridName ?: grid.label,
                    style = MaterialTheme.typography.titleSmall,
                    color = cs.primary,
                )
                val statusText = when {
                    info?.statusDescription != null -> info.statusDescription
                    loading -> "Checking…"
                    error != null -> "Unavailable"
                    else -> "—"
                }
                val statusColor = when {
                    info?.statusIndicator == "none" -> cs.primary
                    info?.statusIndicator in setOf("minor", "major", "critical") -> cs.error
                    error != null && !loading -> cs.error
                    else -> cs.onSurfaceVariant
                }
                Text(stringResource(R.string.shell_grid_splash_status, statusText), style = MaterialTheme.typography.bodySmall, color = statusColor)
                val splashError = info?.error
                if (!splashError.isNullOrBlank()) {
                    Text(
                        stringResource(R.string.shell_grid_splash_note, splashError),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
        }

        if (error != null && !loading) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = cs.errorContainer.copy(alpha = 0.35f),
                border = BorderStroke(1.dp, cs.error.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .linkpointPoliteStatus()
                    .testTag("grid_info_error"),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint = cs.error,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onErrorContainer,
                        )
                    }
                    ThemedButton(
                        onClick = onRefresh,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("grid_info_retry"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.action_retry))
                    }
                }
            }
        }

        if (!info?.activeIncidents.isNullOrEmpty()) {
            ThemedSectionTitle("Active Grid Notices & Incidents")
            for (incident in info.activeIncidents) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = cs.errorContainer.copy(alpha = 0.35f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = incident,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurface,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
        }

        ThemedSectionTitle("Endpoints")
        val splashUrl = LoginClient.sanitizeOptionalHttpUrl(info?.welcomeUrl.orEmpty())
            .ifBlank { LoginClient.sanitizeOptionalHttpUrl(grid.splashUrl) }
        val destinationsUrl = LoginClient.sanitizeOptionalHttpUrl(grid.destinationsUrl)
        val helpUrl = LoginClient.sanitizeOptionalHttpUrl(info?.helpUrl.orEmpty())
            .ifBlank { LoginClient.sanitizeOptionalHttpUrl(grid.helpUrl) }
        val registerUrl = LoginClient.sanitizeOptionalHttpUrl(info?.registerUrl.orEmpty())
            .ifBlank { LoginClient.sanitizeOptionalHttpUrl(grid.registerUrl) }
        val passwordUrl = LoginClient.sanitizeOptionalHttpUrl(info?.passwordUrl.orEmpty())
            .ifBlank { LoginClient.sanitizeOptionalHttpUrl(grid.passwordUrl) }

        InfoKeyValue("Login URI", grid.loginUrl)
        if (splashUrl.isNotEmpty()) {
            InfoLinkRow("Splash URL", splashUrl, modifier = Modifier.testTag("grid_info_splash_link"))
        } else {
            InfoKeyValue("Splash URL", "—")
        }
        if (destinationsUrl.isNotEmpty()) {
            InfoLinkRow("Destinations", destinationsUrl, modifier = Modifier.testTag("grid_info_destinations_link"))
        } else {
            InfoKeyValue("Destinations", "—")
        }
        if (helpUrl.isNotEmpty()) {
            InfoLinkRow(
                label = stringResource(R.string.shell_grid_splash_endpoint_help),
                url = helpUrl,
                modifier = Modifier.testTag("grid_info_help_link"),
            )
        }
        if (registerUrl.isNotEmpty()) {
            InfoLinkRow(
                label = stringResource(R.string.shell_grid_splash_endpoint_sign_up),
                url = registerUrl,
                modifier = Modifier.testTag("grid_info_register_link"),
            )
        }
        if (passwordUrl.isNotEmpty()) {
            InfoLinkRow(
                label = stringResource(R.string.shell_grid_splash_endpoint_reset_password),
                url = passwordUrl,
                modifier = Modifier.testTag("grid_info_password_link"),
            )
        }

        ThemedButton(
            onClick = onRefresh,
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
            variant = ThemedButtonVariant.OUTLINED,
        ) {
            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.shell_grid_splash_refresh_live_grid_info))
        }
    }
}

@Composable
private fun InfoKeyValue(label: String, value: String) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun InfoLinkRow(
    label: String,
    url: String,
    modifier: Modifier = Modifier,
) {
    val safeUrl = LoginClient.sanitizeOptionalHttpUrl(url)
    if (safeUrl.isEmpty()) return
    val uriHandler = LocalUriHandler.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(MaterialTheme.shapes.small)
            .clickable(role = Role.Button) {
                val _ = runCatching { uriHandler.openUri(safeUrl) }
            }
            .padding(vertical = 6.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            text = safeUrl,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            textDecoration = TextDecoration.Underline,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun SlurlWebView(
    url: String,
    reloadKey: String,
    onSlurlSelected: (SlurlDestination) -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestCallback by rememberUpdatedState(onSlurlSelected)
    val context = androidx.compose.ui.platform.LocalContext.current
    var lastLoaded by remember { mutableStateOf("") }
    var retryCount by remember(reloadKey, url) { mutableIntStateOf(0) }
    var crashOrErrorMessage by remember(reloadKey, url, retryCount) { mutableStateOf<String?>(null) }
    var browserLaunchError by remember(reloadKey, url, retryCount) { mutableStateOf<String?>(null) }
    var linkCopied by remember(reloadKey, url, retryCount) { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(reloadKey, url, retryCount) {
        onDispose {
            webViewRef?.let { wv ->
                val _ = runCatching {
                    wv.stopLoading()
                    wv.onPause()
                    wv.loadUrl("about:blank")
                    wv.clearHistory()
                    wv.removeAllViews()
                    wv.destroy()
                }
            }
            webViewRef = null
        }
    }

    if (crashOrErrorMessage != null) {
        Surface(
            modifier = modifier,
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = crashOrErrorMessage ?: "Web preview unavailable",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .linkpointAssertiveAlert()
                        .testTag("slurl_webview_error_alert"),
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemedButton(
                        onClick = {
                            lastLoaded = ""
                            retryCount++
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Text(stringResource(R.string.shell_grid_splash_reload))
                    }
                    ThemedButton(
                        onClick = {
                            browserLaunchError = null
                            linkCopied = false
                            val _ = runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }.onFailure { err ->
                                browserLaunchError = when (err) {
                                    is ActivityNotFoundException -> "No browser app is available to open this link."

                                    else -> err.message?.takeIf { it.isNotBlank() }
                                        ?: "Could not open link in an external browser."
                                }
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(stringResource(R.string.shell_grid_splash_open_in_browser))
                    }
                }
                browserLaunchError?.let { errMsg ->
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .linkpointPoliteStatus()
                            .testTag("slurl_webview_browser_error"),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = errMsg,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            ThemedButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("Grid Link", url))
                                    linkCopied = true
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("slurl_webview_copy_link"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (linkCopied) "Link Copied" else "Copy Link")
                            }
                        }
                    }
                }
            }
        }
        return
    }

    key(reloadKey, url, retryCount) {
        AndroidView(
            modifier = modifier,
            factory = { ctx ->
                WebView(ctx).apply {
                    webViewRef = this
                    setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_BOUND, true)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    settings.loadWithOverviewMode = true
                    settings.useWideViewPort = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.setGeolocationEnabled(false)
                    settings.mediaPlaybackRequiresUserGesture = true
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                            val target = request?.url?.toString() ?: return false
                            val parsed = SlurlParser.parseUrl(target)
                            if (parsed != null) {
                                latestCallback(parsed)
                                return true
                            }
                            return shouldBlockSplashNavigation(target)
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: WebResourceError?,
                        ) {
                            if (request?.isForMainFrame == true) {
                                val desc = error?.description?.toString().orEmpty()
                                crashOrErrorMessage = desc.ifBlank { "Unable to load web preview" }
                            }
                        }

                        override fun onReceivedHttpError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            errorResponse: WebResourceResponse?,
                        ) {
                            if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 200) >= 400) {
                                crashOrErrorMessage = "Page returned HTTP ${errorResponse?.statusCode}"
                            }
                        }

                        override fun onRenderProcessGone(
                            view: WebView?,
                            detail: RenderProcessGoneDetail?,
                        ): Boolean {
                            if (view != null) {
                                (view.parent as? android.view.ViewGroup)?.removeView(view)
                                val _ = runCatching { view.destroy() }
                            }
                            if (webViewRef === view) webViewRef = null
                            crashOrErrorMessage = "Web preview renderer closed — tap Reload or Open in Browser."
                            return true
                        }
                    }
                }
            },
            update = { webView ->
                val loadKey = "$reloadKey|$url|$retryCount"
                if (lastLoaded != loadKey && !shouldBlockSplashNavigation(url)) {
                    lastLoaded = loadKey
                    webView.loadUrl(url)
                }
            },
        )
    }
}
