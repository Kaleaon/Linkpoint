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
import app.linkpoint.viewer.ui.components.AsyncLoadState
import app.linkpoint.viewer.ui.components.ChamferedCornerShape
import app.linkpoint.viewer.ui.components.EntityActionButtonStyle
import app.linkpoint.viewer.ui.components.LinkpointAsyncStateContainer
import app.linkpoint.viewer.ui.components.LinkpointHaptics
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointSnackbarHost
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import app.linkpoint.viewer.ui.components.PredictiveBackContentHost
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.SliderValueUnit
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
import app.linkpoint.viewer.ui.components.loadAsyncListOrError
import app.linkpoint.viewer.ui.components.loadAsyncOrError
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

/**
 * Standalone resident Profile screen mapped to canonical route `PROFILE`
 * (`ScreenSubViewRegistry.SCREEN_PROFILE`) with `2nd Life` and `Picks` sub-views.
 */
@Composable
fun ProfileScreen(
    host: ViewerHost,
    modifier: Modifier = Modifier,
) {
    ProfileScreen(
        host = host,
        modifier = modifier,
        selfIdOverride = host.session.selfId,
        loadProfile = { id -> host.session.requestProfile(id) },
        loadPicks = { id -> host.session.requestAvatarPicks(id) },
    )
}

@Composable
internal fun ProfileScreen(
    host: ViewerHost,
    modifier: Modifier = Modifier,
    selfIdOverride: UUID? = host.session.selfId,
    loadProfile: suspend (UUID) -> AvatarProfile? = { id -> host.session.requestProfile(id) },
    loadPicks: suspend (UUID) -> List<AvatarPickSummary> = { id -> host.session.requestAvatarPicks(id) },
) {
    val cs = MaterialTheme.colorScheme
    val subViews by host.subViews.activeSubViews.collectAsState()
    val activeSubView = subViews[ScreenSubViewRegistry.SCREEN_PROFILE] ?: "2nd_life"
    val selfId = selfIdOverride
    val loadingProfileLabel = stringResource(R.string.loading_profile)
    val profileLoadFailedMsg = stringResource(R.string.profile_load_failed)
    val picksLoadFailedMsg = stringResource(R.string.profile_picks_load_failed)
    val picksEmptyMsg = stringResource(R.string.profile_picks_empty)

    var profileState by remember(selfId) {
        mutableStateOf<AsyncLoadState<AvatarProfile>>(
            if (selfId != null) {
                AsyncLoadState.Loading(loadingProfileLabel)
            } else {
                AsyncLoadState.Error(profileLoadFailedMsg)
            },
        )
    }
    var profileLoadAttempt by remember(selfId) { mutableIntStateOf(0) }

    var picksState by remember(selfId) {
        mutableStateOf<AsyncLoadState<List<AvatarPickSummary>>>(
            if (selfId != null) {
                AsyncLoadState.Loading()
            } else {
                AsyncLoadState.Error(picksLoadFailedMsg)
            },
        )
    }
    var picksLoadAttempt by remember(selfId) { mutableIntStateOf(0) }

    LaunchedEffect(selfId, profileLoadAttempt) {
        if (selfId == null) {
            profileState = AsyncLoadState.Error(profileLoadFailedMsg)
            return@LaunchedEffect
        }
        profileState = AsyncLoadState.Loading(loadingProfileLabel)
        profileState = loadAsyncOrError(
            errorMessage = profileLoadFailedMsg,
            fetch = { loadProfile(selfId) },
        )
    }

    LaunchedEffect(selfId, picksLoadAttempt) {
        if (selfId == null) {
            picksState = AsyncLoadState.Error(picksLoadFailedMsg)
            return@LaunchedEffect
        }
        picksState = AsyncLoadState.Loading()
        picksState = loadAsyncListOrError(
            errorMessage = picksLoadFailedMsg,
            emptyMessage = picksEmptyMsg,
            fetch = { loadPicks(selfId) },
        )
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
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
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

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                if (activeSubView == "picks") {
                    LinkpointAsyncStateContainer(
                        state = picksState,
                        modifier = Modifier.fillMaxWidth(),
                        loadingLayout = LinkpointLoadingLayout.Block,
                        emptyMessage = picksEmptyMsg,
                        errorMessage = picksLoadFailedMsg,
                        onRetry = { picksLoadAttempt++ },
                        testTagPrefix = "profile_picks",
                    ) { loadedPicks ->
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(loadedPicks, key = { it.pickId }) { pick ->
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
                    LinkpointAsyncStateContainer(
                        state = profileState,
                        modifier = Modifier.fillMaxWidth(),
                        loadingLabel = loadingProfileLabel,
                        loadingLayout = LinkpointLoadingLayout.Block,
                        errorMessage = profileLoadFailedMsg,
                        onRetry = { profileLoadAttempt++ },
                        testTagPrefix = "profile_2nd_life",
                    ) { p ->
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
                                    text = "Born: ${p.bornOn.takeIf { it.isNotBlank() } ?: "—"}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.primary,
                                )
                                Text(
                                    text = p.about.takeIf { it.isNotBlank() } ?: "—",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = cs.onSurface,
                                )
                                if (p.profileUrl.isNotBlank()) {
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
    }
}
