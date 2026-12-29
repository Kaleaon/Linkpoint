package app.linkpoint.viewer.ui

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.login.DestinationKind
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.GridLiveInfo
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.GridWebViewStorageManager
import app.linkpoint.viewer.locale.WebViewLocaleGuard
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.opaqueContainerColors
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.AccessibleModalOverlayHost
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.applyThemedWebViewSurface
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.crystal.CrystalLoader
import app.linkpoint.viewer.ui.crystal.CrystalLoaderVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import java.net.URI

enum class GridSplashTab(val label: String, @param:StringRes val labelRes: Int) {
    SPLASH("Splash", labelRes = R.string.enum_grid_splash_tab_splash),
    DESTINATIONS("Destinations", labelRes = R.string.enum_grid_splash_tab_destinations),
    INFO("Grid Info", labelRes = R.string.enum_grid_splash_tab_info),
}

/** Returns the first candidate URL that is a valid public `https://` URL without userinfo, or empty string. */
internal fun selectHttpsSplashUrl(vararg candidates: String?): String = candidates.firstNotNullOfOrNull { raw ->
    raw?.let { LoginClient.sanitizeOptionalHttpsUrl(it) }?.takeIf { it.isNotEmpty() }
}.orEmpty()

/** Returns true when a WebView navigation target must be blocked (anything other than a valid public `https://` URL). */
internal fun shouldBlockSplashNavigation(target: String): Boolean = LoginClient.sanitizeOptionalHttpsUrl(target).isEmpty()

/**
 * Validates a WebView request URL on a background I/O thread (inside `shouldInterceptRequest`),
 * rejecting non-HTTPS URLs, non-public literals, DNS resolution failures, and any host resolving
 * to a non-public IP address under [endpointPolicy].
 */
internal fun shouldBlockSplashSubresource(
    url: String?,
    endpointPolicy: EndpointPolicy = EndpointPolicy.PUBLIC_ONLY,
): Boolean {
    val sanitized = url?.let { LoginClient.sanitizeOptionalHttpsUrl(it) }.orEmpty()
    if (sanitized.isEmpty()) return true
    val host = runCatching { URI(sanitized).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: return true
    return try {
        val _ = endpointPolicy.resolveAndValidate(host, allowTrustedGridPrivateProxy = true)
        false
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        true
    }
}

/**
 * Returns an empty HTTP 403 [WebResourceResponse] when [url] is blocked by the public-only SSRF
 * policy, or `null` to allow WebView to load the request normally.
 */
internal fun interceptSplashWebViewRequest(
    url: String?,
    endpointPolicy: EndpointPolicy = EndpointPolicy.PUBLIC_ONLY,
): WebResourceResponse? {
    if (!shouldBlockSplashSubresource(url, endpointPolicy)) return null
    return WebResourceResponse(
        "text/plain",
        "UTF-8",
        403,
        "Forbidden",
        emptyMap(),
        ByteArrayInputStream(ByteArray(0)),
    )
}

/** Shared live-grid status loader state for both login splash and in-session Help & Grid Status. */
internal data class GridLiveInfoState(
    val info: GridLiveInfo?,
    val error: String?,
    val loading: Boolean,
    val refreshNonce: Int,
    val onRefresh: () -> Unit,
)

@Composable
internal fun rememberGridLiveInfoState(
    host: ViewerHost,
    grid: Grid,
): GridLiveInfoState {
    val context = LocalContext.current
    var liveInfo by remember(grid.key) { mutableStateOf<GridLiveInfo?>(null) }
    var infoError by remember(grid.key) { mutableStateOf<String?>(null) }
    var loadingInfo by remember(grid.key) { mutableStateOf(false) }
    var refreshNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(grid.key, refreshNonce) {
        if (grid.kind == DestinationKind.LINKPOINT_WORLD) {
            liveInfo = null
            infoError = null
            loadingInfo = false
            return@LaunchedEffect
        }
        loadingInfo = true
        infoError = null
        try {
            liveInfo = host.fetchGridLiveInfo(grid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            liveInfo = null
            infoError = e.message?.takeIf { it.isNotBlank() }
                ?: context.getString(R.string.shell_grid_splash_live_status_load_failed)
        } finally {
            loadingInfo = false
        }
    }

    return GridLiveInfoState(
        info = liveInfo,
        error = infoError,
        loading = loadingInfo,
        refreshNonce = refreshNonce,
        onRefresh = { refreshNonce++ },
    )
}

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
    val liveState = rememberGridLiveInfoState(host = host, grid = grid)
    val liveInfo = liveState.info
    val infoError = liveState.error
    val loadingInfo = liveState.loading
    val refreshNonce = liveState.refreshNonce
    val cs = MaterialTheme.colorScheme

    val splashTargetUrl = remember(grid, liveInfo) {
        selectHttpsSplashUrl(liveInfo?.welcomeUrl, grid.splashUrl, grid.destinationsUrl)
    }
    val destinationsTargetUrl = remember(grid) {
        selectHttpsSplashUrl(grid.destinationsUrl, grid.splashUrl)
    }

    ThemedToolPanel(
        title = grid.label,
        subtitle = liveInfo?.statusDescription ?: stringResource(
            if (infoError != null) R.string.shell_grid_splash_live_status_unavailable else R.string.shell_grid_splash_subtitle,
        ),
        modifier = modifier.testTag("grid_splash_panel"),
        headerActions = {
            ThemedIconButton(
                onClick = liveState.onRefresh,
                modifier = Modifier.testTag("grid_splash_refresh").minimumInteractiveComponentSize(),
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.shell_grid_splash_refresh_info_cd), modifier = Modifier.size(18.dp))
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
                label = stringResource(GridSplashTab.SPLASH.labelRes),
                icon = Icons.Filled.Public,
                active = activeTab == GridSplashTab.SPLASH,
                selected = activeTab == GridSplashTab.SPLASH,
                role = Role.Tab,
                onClick = { activeTab = GridSplashTab.SPLASH },
                modifier = Modifier.testTag("grid_splash_tab_splash"),
            )
            ThemedHudChip(
                label = stringResource(GridSplashTab.DESTINATIONS.labelRes),
                icon = Icons.Filled.Explore,
                active = activeTab == GridSplashTab.DESTINATIONS,
                selected = activeTab == GridSplashTab.DESTINATIONS,
                role = Role.Tab,
                onClick = { activeTab = GridSplashTab.DESTINATIONS },
                modifier = Modifier.testTag("grid_splash_tab_destinations"),
            )
            ThemedHudChip(
                label = stringResource(GridSplashTab.INFO.labelRes),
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
                    onRefresh = liveState.onRefresh,
                )
            }
        }
    }

    openWebDialogTab?.let { dialogTab ->
        val targetUrl = if (dialogTab == GridSplashTab.SPLASH) splashTargetUrl else destinationsTargetUrl
        val dialogTitle = if (dialogTab == GridSplashTab.SPLASH) "${grid.label} · Splash" else "${grid.label} · Destinations"
        val webTag = if (dialogTab == GridSplashTab.SPLASH) "grid_splash_webview" else "grid_destinations_webview"
        val reloadPrefix = if (dialogTab == GridSplashTab.SPLASH) "splash" else "dest"
        val webViewDescription = if (dialogTab == GridSplashTab.SPLASH) {
            stringResource(R.string.shell_grid_splash_webview_cd, grid.label)
        } else {
            stringResource(R.string.shell_grid_destinations_webview_cd, grid.label)
        }
        val webController = rememberSlurlWebViewController()
        val appLanguageTag by host.appLanguageTag.collectAsState()
        AccessibleModalOverlayHost(
            paneTitle = dialogTitle,
            onDismiss = { openWebDialogTab = null },
            overlayTestTag = "grid_splash_web_dialog_overlay",
        ) { headerFocusRequester, dismissOverlay ->
            ThemedToolPanel(
                title = dialogTitle,
                subtitle = stringResource(R.string.shell_grid_splash_web_dialog_subtitle),
                onClose = dismissOverlay,
                headerFocusRequester = headerFocusRequester,
                fillHeight = true,
                headerActions = {
                    ThemedIconButton(
                        onClick = { webController.goBack() },
                        enabled = webController.canGoBack,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("grid_splash_webview_back"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.shell_slurl_webview_back_cd),
                        )
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .safeAreaChromePadding()
                    .padding(12.dp)
                    .testTag("grid_splash_web_dialog"),
            ) {
                SlurlWebView(
                    url = targetUrl,
                    reloadKey = "${grid.key}:$reloadPrefix:$refreshNonce",
                    gridCacheKey = GridCacheKey.fromGrid(grid),
                    webViewStorage = host.webViewStorage,
                    controller = webController,
                    contentDescription = webViewDescription,
                    appLanguageTag = appLanguageTag,
                    onSlurlSelected = { dest ->
                        onSelectDestination(dest)
                        dismissOverlay()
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
internal fun GridInfoDetails(
    grid: Grid,
    info: GridLiveInfo?,
    error: String?,
    loading: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    showSectionTitle: Boolean = true,
    showEndpoints: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (loading) {
            LinkpointLoadingState(
                layout = LinkpointLoadingLayout.Inline,
                label = stringResource(R.string.shell_grid_splash_querying_live_grid_status),
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.testTag("grid_info_loading_state"),
            )
        }
        if (showSectionTitle) {
            ThemedSectionTitle(stringResource(R.string.shell_help_live_grid_status_title))
        }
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
                color = cs.subtleContainerTint(ContainerTone.ERROR),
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
            ThemedSectionTitle(stringResource(R.string.shell_help_active_incidents_title))
            for (incident in info.activeIncidents) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = cs.subtleContainerTint(ContainerTone.ERROR),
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

        if (showEndpoints) {
            ThemedSectionTitle(stringResource(R.string.shell_grid_splash_endpoints))
            val splashUrl = LoginClient.sanitizeOptionalHttpUrl(info?.welcomeUrl.orEmpty())
                .ifBlank { LoginClient.sanitizeOptionalHttpUrl(grid.splashUrl) }
            val destinationsUrl = LoginClient.sanitizeOptionalHttpUrl(grid.destinationsUrl)
            val helpUrl = LoginClient.sanitizeOptionalHttpUrl(info?.helpUrl.orEmpty())
                .ifBlank { LoginClient.sanitizeOptionalHttpUrl(grid.helpUrl) }
            val registerUrl = LoginClient.sanitizeOptionalHttpUrl(info?.registerUrl.orEmpty())
                .ifBlank { LoginClient.sanitizeOptionalHttpUrl(grid.registerUrl) }
            val passwordUrl = LoginClient.sanitizeOptionalHttpUrl(info?.passwordUrl.orEmpty())
                .ifBlank { LoginClient.sanitizeOptionalHttpUrl(grid.passwordUrl) }

            InfoKeyValue(stringResource(R.string.shell_grid_splash_endpoint_login_uri), grid.loginUrl)
            if (splashUrl.isNotEmpty()) {
                InfoLinkRow(stringResource(R.string.shell_grid_splash_endpoint_splash_url), splashUrl, modifier = Modifier.testTag("grid_info_splash_link"))
            } else {
                InfoKeyValue(stringResource(R.string.shell_grid_splash_endpoint_splash_url), "—")
            }
            if (destinationsUrl.isNotEmpty()) {
                InfoLinkRow(stringResource(R.string.shell_grid_splash_endpoint_destinations), destinationsUrl, modifier = Modifier.testTag("grid_info_destinations_link"))
            } else {
                InfoKeyValue(stringResource(R.string.shell_grid_splash_endpoint_destinations), "—")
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
        }

        ThemedButton(
            onClick = onRefresh,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("grid_info_refresh_btn"),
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
internal fun InfoLinkRow(
    label: String,
    url: String,
    modifier: Modifier = Modifier,
    showExternalIcon: Boolean = false,
) {
    val safeUrl = LoginClient.sanitizeOptionalHttpUrl(url)
    if (safeUrl.isEmpty()) return
    val uriHandler = LocalUriHandler.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(MaterialTheme.shapes.small)
            .audioClickable(role = Role.Button) {
                val _ = runCatching { uriHandler.openUri(safeUrl) }
            }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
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
        if (showExternalIcon) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Stable
internal class SlurlWebViewController {
    var canGoBack by mutableStateOf(false)
        internal set
    var isLoading by mutableStateOf(false)
        internal set
    var loadProgress by mutableIntStateOf(0)
        internal set

    internal var onGoBack: (() -> Unit)? = null
    internal var onReload: (() -> Unit)? = null

    fun goBack() {
        if (canGoBack) {
            onGoBack?.invoke()
        }
    }

    fun reload() {
        onReload?.invoke()
    }

    internal fun onPageStarted(canGoBack: Boolean) {
        this.isLoading = true
        this.loadProgress = 0
        this.canGoBack = canGoBack
    }

    internal fun onProgressChanged(newProgress: Int, canGoBack: Boolean) {
        val clamped = newProgress.coerceIn(0, 100)
        this.loadProgress = clamped
        this.canGoBack = canGoBack
        if (clamped >= 100) {
            this.isLoading = false
        }
    }

    internal fun onPageFinished(canGoBack: Boolean) {
        this.isLoading = false
        this.loadProgress = 100
        this.canGoBack = canGoBack
    }

    internal fun onError() {
        this.isLoading = false
        this.loadProgress = 0
        this.canGoBack = false
    }

    internal fun reset() {
        this.canGoBack = false
        this.isLoading = false
        this.loadProgress = 0
    }
}

@Composable
internal fun rememberSlurlWebViewController(): SlurlWebViewController = remember { SlurlWebViewController() }

@Composable
internal fun SlurlWebViewErrorFallback(
    errorMessage: String,
    url: String,
    onReload: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenInBrowser: (() -> Unit)? = null,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var browserLaunchError by remember(url, errorMessage) { mutableStateOf<String?>(null) }
    var linkCopied by remember(url, errorMessage) { mutableStateOf(false) }

    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .linkpointAssertiveAlert()
                    .testTag("slurl_webview_error_alert"),
            )
            Spacer(Modifier.height(10.dp))
            ThemedFlowActionRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            ) {
                ThemedButton(
                    onClick = onReload,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("slurl_webview_error_reload"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Text(stringResource(R.string.shell_grid_splash_reload))
                }
                ThemedButton(
                    onClick = {
                        if (onOpenInBrowser != null) {
                            onOpenInBrowser()
                        } else {
                            browserLaunchError = null
                            linkCopied = false
                            val _ = runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }.onFailure { err ->
                                browserLaunchError = when (err) {
                                    is ActivityNotFoundException ->
                                        context.getString(R.string.world_shared_media_error_no_browser)

                                    else -> err.message?.takeIf { it.isNotBlank() }
                                        ?: context.getString(R.string.shell_grid_splash_open_link_failed)
                                }
                            }
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("slurl_webview_error_open_browser"),
                ) {
                    Text(stringResource(R.string.shell_grid_splash_open_in_browser))
                }
            }
            browserLaunchError?.let { errMsg ->
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.opaqueContainerColors(ContainerTone.ERROR).container,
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
                                val cm = context.getSystemService(ClipboardManager::class.java)
                                cm?.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.shell_grid_splash_link_clipboard_label), url))
                                linkCopied = true
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("slurl_webview_copy_link"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(if (linkCopied) R.string.shell_action_link_copied else R.string.shell_action_copy_link))
                        }
                    }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun SlurlWebView(
    url: String,
    reloadKey: String,
    onSlurlSelected: (SlurlDestination) -> Unit,
    modifier: Modifier = Modifier,
    gridCacheKey: String = GridCacheKey.DEFAULT,
    webViewStorage: GridWebViewStorageManager? = null,
    controller: SlurlWebViewController = rememberSlurlWebViewController(),
    contentDescription: String? = null,
    appLanguageTag: String = "",
) {
    val context = LocalContext.current
    val surfaceColor = MaterialTheme.colorScheme.surface
    val isDark = !LocalLinkpoint.current.isLight
    val latestCallback by rememberUpdatedState(onSlurlSelected)
    val resolvedContentDescription = contentDescription?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.shell_slurl_webview_default_cd)
    var lastLoaded by remember(gridCacheKey) { mutableStateOf("") }
    var retryCount by remember(reloadKey, url, gridCacheKey, appLanguageTag) { mutableIntStateOf(0) }
    var crashOrErrorMessage by remember(reloadKey, url, retryCount, gridCacheKey, appLanguageTag) { mutableStateOf<String?>(null) }
    var webViewRef by remember(reloadKey, url, retryCount, gridCacheKey, appLanguageTag) { mutableStateOf<WebView?>(null) }

    BackHandler(enabled = controller.canGoBack) {
        controller.goBack()
    }

    DisposableEffect(controller, reloadKey, url, retryCount, gridCacheKey, appLanguageTag) {
        controller.onGoBack = {
            webViewRef?.let { wv ->
                if (wv.canGoBack()) {
                    wv.goBack()
                    controller.canGoBack = wv.canGoBack()
                } else {
                    controller.canGoBack = false
                }
            }
        }
        controller.onReload = {
            val wv = webViewRef
            if (crashOrErrorMessage != null || wv == null) {
                lastLoaded = ""
                retryCount++
            } else {
                wv.reload()
            }
        }
        onDispose {
            controller.onGoBack = null
            controller.onReload = null
        }
    }

    DisposableEffect(reloadKey, url, retryCount, gridCacheKey, appLanguageTag) {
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
                webViewStorage?.detachWebView(wv, gridCacheKey)
            }
            webViewRef = null
            controller.reset()
        }
    }

    if (crashOrErrorMessage != null) {
        SlurlWebViewErrorFallback(
            errorMessage = crashOrErrorMessage
                ?: stringResource(R.string.shell_slurl_webview_preview_unavailable),
            url = url,
            onReload = {
                lastLoaded = ""
                retryCount++
            },
            modifier = modifier,
        )
        return
    }

    val loadingLabel = if (controller.loadProgress in 1..99) {
        stringResource(R.string.shell_slurl_webview_loading_progress, controller.loadProgress)
    } else {
        stringResource(R.string.shell_slurl_webview_loading)
    }

    Column(modifier = modifier) {
        if (controller.isLoading) {
            LinkpointLoadingState(
                layout = LinkpointLoadingLayout.Inline,
                label = loadingLabel,
                boundedAnimation = true,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("slurl_webview_loading_banner"),
            )
        }
        key(reloadKey, url, retryCount, gridCacheKey, appLanguageTag) {
            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .semantics { this.contentDescription = resolvedContentDescription }
                    .testTag("slurl_webview_android_view"),
                factory = { ctx ->
                    WebViewLocaleGuard.createWebView(ctx).apply {
                        webViewRef = this
                        this.contentDescription = resolvedContentDescription
                        applyThemedWebViewSurface(this, surfaceColor, isDark)
                        val _ = webViewStorage?.attachWebView(this, gridCacheKey)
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
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                controller.onProgressChanged(
                                    newProgress = newProgress,
                                    canGoBack = view?.canGoBack() == true,
                                )
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                controller.onPageStarted(canGoBack = view?.canGoBack() == true)
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                controller.onPageFinished(canGoBack = view?.canGoBack() == true)
                            }

                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                val target = request?.url?.toString() ?: return false
                                val parsed = SlurlParser.parseUrl(target)
                                if (parsed != null) {
                                    latestCallback(parsed)
                                    return true
                                }
                                return shouldBlockSplashNavigation(target)
                            }

                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): WebResourceResponse? = interceptSplashWebViewRequest(request?.url?.toString())

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?,
                            ) {
                                if (request?.isForMainFrame == true) {
                                    controller.onError()
                                    val desc = error?.description?.toString().orEmpty()
                                    crashOrErrorMessage = desc.ifBlank {
                                        context.getString(R.string.shell_slurl_webview_preview_load_failed)
                                    }
                                }
                            }

                            override fun onReceivedHttpError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                errorResponse: WebResourceResponse?,
                            ) {
                                if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 200) >= 400) {
                                    controller.onError()
                                    crashOrErrorMessage = context.getString(
                                        R.string.shell_slurl_webview_http_error,
                                        errorResponse?.statusCode ?: 0,
                                    )
                                }
                            }

                            override fun onRenderProcessGone(
                                view: WebView?,
                                detail: RenderProcessGoneDetail?,
                            ): Boolean {
                                if (view != null) {
                                    (view.parent as? android.view.ViewGroup)?.removeView(view)
                                    val _ = runCatching { view.destroy() }
                                    webViewStorage?.detachWebView(view, gridCacheKey)
                                }
                                if (webViewRef === view) webViewRef = null
                                controller.onError()
                                crashOrErrorMessage =
                                    context.getString(R.string.shell_slurl_webview_renderer_closed)
                                return true
                            }
                        }
                    }
                },
                update = { webView ->
                    webView.contentDescription = resolvedContentDescription
                    applyThemedWebViewSurface(webView, surfaceColor, isDark)
                    val loadKey = "$reloadKey|$url|$retryCount|$gridCacheKey|$appLanguageTag"
                    if (lastLoaded != loadKey && !shouldBlockSplashNavigation(url)) {
                        lastLoaded = loadKey
                        val headers = WebViewLocaleGuard.acceptLanguageHeaders(
                            context = webView.context,
                            explicitLanguageTag = appLanguageTag.takeIf { it.isNotBlank() },
                        )
                        webView.loadUrl(url, headers)
                    }
                },
            )
        }
    }
}
