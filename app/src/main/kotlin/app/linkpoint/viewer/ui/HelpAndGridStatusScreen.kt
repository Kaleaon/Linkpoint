package app.linkpoint.viewer.ui

import android.content.ClipData
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.linkpoint.core.ViewerIdentity
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.viewer.AppVersion
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.opaqueContainerColors
import app.linkpoint.viewer.ui.components.ResponsiveLazyColumn
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import kotlinx.coroutines.launch
import java.net.URI

/** Sanitized, non-PII session & viewer summary suitable for support tickets and bug reports. */
data class SystemInfoSnapshot(
    val viewerChannel: String,
    val versionName: String,
    val versionCode: Int,
    val gridLabel: String,
    val connectionState: String,
    val regionName: String?,
    val regionHandle: Long?,
    val circuitRemote: String?,
    val capabilityCount: Int,
    val androidRelease: String,
    val androidSdkInt: Int,
)

/**
 * Formats a plain-text system info summary matching Firestorm's Help -> About copy pattern.
 * Unknown fields render as `"—"` (never invented), and no credentials, session tokens,
 * agent passwords, or raw device IDs are ever included.
 */
object SystemInfoFormatter {
    private const val UNKNOWN = "—"

    fun format(snapshot: SystemInfoSnapshot): String {
        val channel = snapshot.viewerChannel.trim().ifEmpty { UNKNOWN }
        val versionName = snapshot.versionName.trim().ifEmpty { UNKNOWN }
        val gridLabel = snapshot.gridLabel.trim().ifEmpty { UNKNOWN }
        val connState = snapshot.connectionState.trim().ifEmpty { UNKNOWN }
        val regionName = snapshot.regionName?.trim()?.takeIf { it.isNotEmpty() } ?: UNKNOWN
        val regionHandle = snapshot.regionHandle?.toString() ?: UNKNOWN
        val circuit = snapshot.circuitRemote?.trim()?.takeIf { it.isNotEmpty() } ?: UNKNOWN
        val androidRelease = snapshot.androidRelease.trim().ifEmpty { UNKNOWN }
        val capCount = snapshot.capabilityCount.coerceAtLeast(0)

        return buildString {
            appendLine("Viewer: $channel $versionName (${snapshot.versionCode})")
            appendLine("Grid: $gridLabel")
            appendLine("Connection: $connState")
            appendLine("Region: $regionName ($regionHandle)")
            appendLine("Circuit: $circuit")
            appendLine("Capabilities: $capCount")
            append("Android: $androidRelease (API ${snapshot.androidSdkInt})")
        }
    }
}

/**
 * Derives a sanitized human-readable `https://` grid status page origin from a Statuspage API URL
 * (e.g. `https://status.secondlifegrid.net/api/v2/summary.json` -> `https://status.secondlifegrid.net`).
 * Returns an empty string when the input is blank, non-HTTPS, or invalid.
 */
internal fun resolveGridStatusPageUrl(statusApiUrl: String): String {
    val safeApiUrl = LoginClient.sanitizeOptionalHttpsUrl(statusApiUrl)
    if (safeApiUrl.isEmpty()) return ""
    val uri = runCatching { URI(safeApiUrl) }.getOrNull() ?: return ""
    val host = uri.host?.takeIf { it.isNotBlank() } ?: return ""
    val portSuffix = if (uri.port != -1 && uri.port != 443) ":${uri.port}" else ""
    return LoginClient.sanitizeOptionalHttpsUrl("https://$host$portSuffix")
}

private data class HelpSupportLink(
    val label: String,
    val url: String,
    val testTag: String,
)

/**
 * In-session Help & Grid Status screen under More -> Viewer & System.
 * Displays live grid status and active incidents via shared [GridInfoDetails],
 * sanitized external support/grid links, and one-tap system info copy.
 */
@Composable
fun HelpAndGridStatusScreen(
    host: ViewerHost,
    onOpenDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val session = host.session
    val connState by session.state.collectAsState()
    val region by session.region.collectAsState()
    val caps by session.capabilities.collectAsState()
    val customGrids by host.customGrids.collectAsState()

    val activeGrid = remember(host.prefs.gridKey, customGrids) {
        Grid.byKey(host.prefs.gridKey, customGrids)
    }
    val liveState = rememberGridLiveInfoState(host = host, grid = activeGrid)
    val appVersion = remember(context) { AppVersion.read(context) }

    var copiedNotice by remember { mutableStateOf<String?>(null) }
    val copiedMessage = stringResource(R.string.shell_help_system_info_copied)

    val helpUrl = LoginClient.sanitizeOptionalHttpUrl(liveState.info?.helpUrl.orEmpty())
        .ifBlank { LoginClient.sanitizeOptionalHttpUrl(activeGrid.helpUrl) }
    val statusPageUrl = remember(activeGrid.statusApiUrl) {
        resolveGridStatusPageUrl(activeGrid.statusApiUrl)
    }
    val termsUrl = LoginClient.sanitizeOptionalHttpUrl(activeGrid.termsUrl)
    val splashUrl = LoginClient.sanitizeOptionalHttpUrl(liveState.info?.welcomeUrl.orEmpty())
        .ifBlank { LoginClient.sanitizeOptionalHttpUrl(activeGrid.splashUrl) }
    val destinationsUrl = LoginClient.sanitizeOptionalHttpUrl(activeGrid.destinationsUrl)
    val registerUrl = LoginClient.sanitizeOptionalHttpUrl(liveState.info?.registerUrl.orEmpty())
        .ifBlank { LoginClient.sanitizeOptionalHttpUrl(activeGrid.registerUrl) }
    val passwordUrl = LoginClient.sanitizeOptionalHttpUrl(liveState.info?.passwordUrl.orEmpty())
        .ifBlank { LoginClient.sanitizeOptionalHttpUrl(activeGrid.passwordUrl) }

    val supportLinks = buildList {
        if (helpUrl.isNotEmpty()) {
            add(
                HelpSupportLink(
                    label = stringResource(R.string.shell_grid_splash_endpoint_help),
                    url = helpUrl,
                    testTag = "help_grid_link_help",
                ),
            )
        }
        if (statusPageUrl.isNotEmpty()) {
            add(
                HelpSupportLink(
                    label = stringResource(R.string.shell_help_link_status_page),
                    url = statusPageUrl,
                    testTag = "help_grid_link_status_page",
                ),
            )
        }
        if (termsUrl.isNotEmpty()) {
            add(
                HelpSupportLink(
                    label = stringResource(R.string.shell_help_link_terms),
                    url = termsUrl,
                    testTag = "help_grid_link_terms",
                ),
            )
        }
        if (splashUrl.isNotEmpty()) {
            add(
                HelpSupportLink(
                    label = stringResource(R.string.shell_help_link_splash),
                    url = splashUrl,
                    testTag = "help_grid_link_splash",
                ),
            )
        }
        if (destinationsUrl.isNotEmpty()) {
            add(
                HelpSupportLink(
                    label = stringResource(R.string.shell_help_link_destinations),
                    url = destinationsUrl,
                    testTag = "help_grid_link_destinations",
                ),
            )
        }
        if (registerUrl.isNotEmpty()) {
            add(
                HelpSupportLink(
                    label = stringResource(R.string.shell_grid_splash_endpoint_sign_up),
                    url = registerUrl,
                    testTag = "help_grid_link_register",
                ),
            )
        }
        if (passwordUrl.isNotEmpty()) {
            add(
                HelpSupportLink(
                    label = stringResource(R.string.shell_grid_splash_endpoint_reset_password),
                    url = passwordUrl,
                    testTag = "help_grid_link_password",
                ),
            )
        }
    }

    val noRegionLabel = stringResource(R.string.shell_help_no_region)
    val androidRelease = Build.VERSION.RELEASE?.takeIf { it.isNotBlank() } ?: "—"
    val androidSdkInt = Build.VERSION.SDK_INT

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        ResponsiveLazyColumn(
            modifier = Modifier.fillMaxSize(),
            listModifier = Modifier.testTag("help_grid_status_screen"),
            maxWidth = 780.dp,
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "live_grid_status") {
                ThemedToolPanel(
                    title = stringResource(R.string.shell_help_live_grid_status_title),
                    subtitle = activeGrid.label,
                    modifier = Modifier.testTag("help_grid_status_live_panel"),
                    headerActions = {
                        ThemedIconButton(
                            onClick = liveState.onRefresh,
                            modifier = Modifier
                                .testTag("help_grid_status_refresh_icon")
                                .minimumInteractiveComponentSize(),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = stringResource(R.string.shell_grid_splash_refresh_live_grid_info),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    },
                ) {
                    GridInfoDetails(
                        grid = activeGrid,
                        info = liveState.info,
                        error = liveState.error,
                        loading = liveState.loading,
                        onRefresh = liveState.onRefresh,
                        showSectionTitle = false,
                        showEndpoints = false,
                    )
                }
            }

            item(key = "support_grid_links") {
                ThemedToolPanel(
                    title = stringResource(R.string.shell_help_support_links_title),
                    modifier = Modifier.testTag("help_grid_status_links_panel"),
                ) {
                    if (supportLinks.isEmpty()) {
                        Text(
                            text = stringResource(R.string.shell_help_no_support_links),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.testTag("help_grid_links_empty"),
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (link in supportLinks) {
                                InfoLinkRow(
                                    label = link.label,
                                    url = link.url,
                                    modifier = Modifier.testTag(link.testTag),
                                    showExternalIcon = true,
                                )
                            }
                        }
                    }
                }
            }

            item(key = "about_system_info") {
                val circuitRemote = session.currentCircuit?.remote?.toString()
                ThemedToolPanel(
                    title = stringResource(R.string.shell_help_about_system_info_title),
                    subtitle = "${connState.name} · ${region?.name ?: noRegionLabel}",
                    modifier = Modifier.testTag("help_grid_status_about_panel"),
                ) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = cs.surfaceContainerHighest.copy(alpha = 0.6f),
                        border = BorderStroke(1.dp, cs.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("help_system_info_card"),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.shell_bug_report_viewer,
                                    ViewerIdentity.CHANNEL,
                                    appVersion.versionName,
                                    appVersion.versionCode,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                text = stringResource(R.string.shell_help_grid_label, activeGrid.label),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                text = stringResource(
                                    R.string.shell_bug_report_region_handle,
                                    region?.name ?: "—",
                                    region?.handle?.toString() ?: "—",
                                ),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                text = stringResource(
                                    R.string.shell_bug_report_circuit,
                                    circuitRemote ?: "—",
                                ),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                text = stringResource(R.string.shell_help_capabilities_count, caps.size),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                text = stringResource(R.string.shell_help_android_os, androidRelease, androidSdkInt),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }

                    copiedNotice?.let { notice ->
                        val noticeColors = cs.opaqueContainerColors(ContainerTone.PRIMARY)
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = noticeColors.container,
                            border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.4f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .linkpointPoliteStatus()
                                .testTag("help_system_info_copied_notice"),
                        ) {
                            Text(
                                text = notice,
                                style = MaterialTheme.typography.labelMedium,
                                color = noticeColors.content,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }

                    ThemedButton(
                        onClick = {
                            val formatted = SystemInfoFormatter.format(
                                SystemInfoSnapshot(
                                    viewerChannel = ViewerIdentity.CHANNEL,
                                    versionName = appVersion.versionName,
                                    versionCode = appVersion.versionCode,
                                    gridLabel = activeGrid.label,
                                    connectionState = connState.name,
                                    regionName = region?.name,
                                    regionHandle = region?.handle,
                                    circuitRemote = circuitRemote,
                                    capabilityCount = caps.size,
                                    androidRelease = androidRelease,
                                    androidSdkInt = androidSdkInt,
                                ),
                            )
                            scope.launch {
                                clipboard.setClipEntry(
                                    ClipData.newPlainText("Linkpoint System Info", formatted).toClipEntry(),
                                )
                                copiedNotice = copiedMessage
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("help_copy_system_info_btn"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.shell_help_copy_system_info))
                    }

                    ThemedButton(
                        onClick = onOpenDiagnostics,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("help_open_diagnostics_btn"),
                        variant = ThemedButtonVariant.TEXT,
                    ) {
                        Text(stringResource(R.string.shell_help_open_diagnostics))
                    }
                }
            }
        }
    }
}
