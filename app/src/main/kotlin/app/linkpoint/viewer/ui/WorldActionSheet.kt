package app.linkpoint.viewer.ui

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AttachMoney
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EventSeat
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.OndemandVideo
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.scene.AssetBlacklistType
import app.linkpoint.core.scene.AvatarComplexityReport
import app.linkpoint.core.scene.AvatarRenderOverride
import app.linkpoint.core.scene.CameraFocusTarget
import app.linkpoint.core.scene.ObjectCostData
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.SculptKind
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WorldBeacon
import app.linkpoint.core.scene.WorldPicker
import app.linkpoint.viewer.R
import app.linkpoint.viewer.UnpackProgressState
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.opaqueContainerColors
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedClickableSurface
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

/** Maximum number of top-level primary action chips rendered before progressive disclosure accordions (PR #225). */
internal const val MAX_PRIMARY_ACTIONS = 6

@Composable
private fun WorldActionSharedMediaBanner(
    mediaFace: SharedMediaLogic.ResolvedMediaFace,
    mediaImpl: ObjectMediaPlayback.MediaImplState?,
    onOpen: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val activeMediaUrl = SharedMediaLogic.activeUrlFor(mediaFace.entry, mediaImpl)
    val stateLabel = stringResource(SharedMediaLogic.playbackStateLabelRes(mediaImpl?.state))
    ThemedClickableSurface(
        onClick = onOpen,
        color = cs.surfaceContainerHigh,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("world_action_media_url_badge"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Public,
                contentDescription = null,
                tint = cs.primary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = SharedMediaLogic.formatDisplayUrl(activeMediaUrl),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(
                    R.string.world_shared_media_badge_status,
                    mediaFace.faceIndex,
                    stateLabel,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = cs.primary,
            )
        }
    }
}

@Composable
internal fun WorldActionAccordionSection(
    title: String,
    icon: ImageVector,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    count: Int? = null,
    isDanger: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val expandedStateDesc = stringResource(R.string.world_action_accordion_expanded)
    val collapsedStateDesc = stringResource(R.string.world_action_accordion_collapsed)
    val headerBg = if (isDanger) cs.subtleContainerTint(ContainerTone.ERROR) else cs.surfaceContainerHigh
    val headerBorder = if (isDanger) cs.error.copy(alpha = 0.45f) else cs.outlineVariant.copy(alpha = 0.55f)
    val accentTint = if (isDanger) cs.error else cs.primary
    val titleColor = if (isDanger) cs.error else cs.onSurface

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ThemedClickableSurface(
            onClick = onToggle,
            color = headerBg,
            shape = MaterialTheme.shapes.small,
            border = BorderStroke(1.dp, headerBorder),
            modifier = modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .semantics {
                    stateDescription = if (expanded) expandedStateDesc else collapsedStateDesc
                },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accentTint,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (count != null && count > 0) {
                    Surface(
                        color = if (isDanger) cs.errorContainer else cs.surfaceContainerHighest,
                        shape = MaterialTheme.shapes.extraSmall,
                    ) {
                        Text(
                            text = count.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isDanger) cs.onErrorContainer else cs.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = null,
                    tint = if (isDanger) cs.error else cs.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content,
            )
        }
    }
}

/**
 * Localized RLVa reach-block notice: a known finite limit is shown, while an
 * unknown, non-finite, or negative limit uses the distance-free notice
 * instead of a fabricated "max 0 m" (same contract as
 * [SharedMediaRecovery.touchBlockedNotice]).
 */
internal data class RlvaReachBlockedNotice(
    @StringRes val resId: Int,
    val maxDistanceMeters: Float?,
)

internal fun rlvaTouchBlockedNotice(maxDistanceMeters: Float?): RlvaReachBlockedNotice = if (maxDistanceMeters != null && maxDistanceMeters.isFinite() && maxDistanceMeters >= 0f) {
    RlvaReachBlockedNotice(R.string.world_action_sheet_touch_blocked_rlva_max, maxDistanceMeters)
} else {
    RlvaReachBlockedNotice(R.string.world_shared_media_error_touch_rlva_unknown_distance, null)
}

internal fun rlvaSitBlockedNotice(maxDistanceMeters: Float?): RlvaReachBlockedNotice = if (maxDistanceMeters != null && maxDistanceMeters.isFinite() && maxDistanceMeters >= 0f) {
    RlvaReachBlockedNotice(R.string.world_action_sheet_sit_blocked_rlva_max, maxDistanceMeters)
} else {
    RlvaReachBlockedNotice(R.string.world_action_sit_blocked_rlva, null)
}

internal fun Context.rlvaReachBlockedMessage(notice: RlvaReachBlockedNotice): String = notice.maxDistanceMeters?.let { limit ->
    getString(notice.resId, LocaleFormatters.formatMeters(limit))
} ?: getString(notice.resId)

internal fun worldActionUnpackStatusMessage(progress: UnpackProgressState): UiText? = when (progress) {
    is UnpackProgressState.Working -> progress.stepLabel
    is UnpackProgressState.Done -> progress.summary
    is UnpackProgressState.Unconfirmed -> progress.reason
    is UnpackProgressState.Error -> progress.reason
    UnpackProgressState.Idle -> null
}

/**
 * Resolve a display label for an in-world object using simulator ObjectProperties, known names,
 * hover text, or a plain localized fallback.
 */
internal fun resolveObjectDisplayName(
    obj: SimObject,
    props: ObjectPropertiesInfo?,
    knownNames: Map<UUID, String>,
    fallbackLabel: String = "Unnamed object",
): String {
    val fullId = obj.fullId
    return props?.name?.takeIf { it.isNotBlank() }
        ?: fullId?.let { knownNames[it] }?.takeIf { it.isNotBlank() }
        ?: obj.text
            ?.lineSequence()
            ?.firstOrNull()
            ?.take(42)
            ?.takeIf { it.isNotBlank() }
        ?: fallbackLabel
}

/**
 * Resolve an object's owner name strictly per FAKE_DATA_POLICY: unknown owners render as "—".
 */
internal fun resolveObjectOwnerName(
    obj: SimObject,
    props: ObjectPropertiesInfo?,
    knownNames: Map<UUID, String>,
): String {
    val ownerId = props?.ownerId ?: obj.ownerId ?: return "—"
    if (ownerId.mostSignificantBits == 0L && ownerId.leastSignificantBits == 0L) return "—"
    return knownNames[ownerId]?.takeIf { it.isNotBlank() } ?: "—"
}

internal fun objectGeometryKindLabel(
    obj: SimObject,
    genericLabel: String = "Object",
    treeLabel: String = "Tree",
    grassLabel: String = "Grass",
    meshLabel: String = "Mesh",
    sculptLabel: String = "Sculpt",
    primLabel: String = "Prim",
): String = when {
    obj.isTree -> treeLabel
    obj.isGrass -> grassLabel
    obj.sculpt?.kind == SculptKind.MESH -> meshLabel
    obj.sculpt != null -> sculptLabel
    obj.pcode == PCode.PRIM -> primLabel
    else -> genericLabel
}

/** True when [obj] is a non-avatar world object that the local resident can attach directly. */
internal fun canAttachWorldObject(
    obj: SimObject,
    attachRoot: SimObject?,
    ownerId: UUID?,
    selfId: UUID?,
): Boolean {
    if (obj.isAvatar || attachRoot != null) return false
    if (selfId == null) return false
    val resolvedOwner = ownerId?.takeUnless { it.mostSignificantBits == 0L && it.leastSignificantBits == 0L }
    return resolvedOwner == null || resolvedOwner == selfId
}

/** True when [attachRoot] is currently worn by the local avatar. */
internal fun isLocalWornAttachment(
    attachRoot: SimObject?,
    selfAvatarLocalId: Long?,
): Boolean = attachRoot != null && selfAvatarLocalId != null && attachRoot.parentId == selfAvatarLocalId

/** True when [obj] is a non-avatar, non-attachment world object eligible for world derez/delete/unpack actions. */
internal fun canPerformWorldObjectInventoryActions(
    obj: SimObject,
    attachRoot: SimObject?,
): Boolean = !obj.isAvatar && attachRoot == null

/**
 * Resolves a non-avatar [PickHit] to its linkset root in [scene], keeping [hit] unchanged when
 * it is an avatar, already the root, or missing its parent chain in [scene].
 */
internal fun resolveLinksetRootHit(
    scene: app.linkpoint.core.scene.SceneStore,
    hit: PickHit,
    liveObj: SimObject = hit.obj,
): PickHit {
    if (hit.isAvatar) return hit
    val resolvedObj = scene.linksetRoot(liveObj) ?: liveObj
    return if (resolvedObj.localId == hit.obj.localId) {
        hit
    } else {
        hit.copy(obj = resolvedObj, fullId = resolvedObj.fullId, faceIndex = -1)
    }
}

/**
 * Compact contextual 3D object/avatar sheet shown when the resident taps a target in the 3D
 * viewport (or presses Interact via reticle / keyboard / gamepad). Shows object name, owner,
 * distance, and grouped Primary, Build & Inventory, and Danger & Moderation actions (or
 * Interact and Moderation sections for avatars), adapting to all 8 Layout Packs.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WorldActionSheet(
    host: ViewerHost,
    hit: PickHit,
    avatarComplexity: AvatarComplexityReport?,
    onFocusCamera: (CameraFocusTarget) -> Unit,
    modifier: Modifier = Modifier,
    onOpenBuildStudio: (PickHit, BuildStudioTab) -> Unit = { _, _ -> },
    onOpenSharedMedia: (PickHit, Int) -> Unit = { _, _ -> },
    onScanSign: (PickHit) -> Unit = {},
    onUnpackRezzedObject: (SimObject, String?) -> Unit = { target, name -> host.unpackRezzedObject(target, name) },
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val session = host.session
    val scope = rememberCoroutineScope()
    val sessionState by session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val capabilities by session.capabilities.collectAsState()
    val hasObjectCostCap = !capabilities["GetObjectCost"].isNullOrBlank()
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    val isSeated by session.isSeated.collectAsState()
    val propsMap by session.objectProperties.collectAsState()
    val knownNames by session.knownNames.collectAsState()
    val mutedIds by session.mutedIds.collectAsState()
    val overrides by host.avatarOverrides.collectAsState()
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by session.rlvaRestrictions.collectAsState()
    val quantizedAgentPos by rememberRlvaReachAgentPosition(session.agentPosition)
    val obj = hit.obj
    val targetId = hit.fullId ?: obj.fullId
    val hideNames =
        remember(rlvaEnabled, rlvaRestrictions) {
            rlvaEnabled && !session.rlva.canShowNames()
        }
    val touchReach =
        remember(rlvaEnabled, rlvaRestrictions, quantizedAgentPos, obj.localId, hit.worldPoint) {
            session.queryRlvaTouchReach(
                localId = obj.localId,
                position = hit.worldPoint,
                rlvaEnabled = rlvaEnabled,
            )
        }
    val maxTouchDist = touchReach.maxDistanceMeters
    val touchBlockedByRlva = touchReach.blockedByRlva
    val sitReach =
        remember(rlvaEnabled, rlvaRestrictions, quantizedAgentPos, targetId) {
            session.queryRlvaSitReach(
                targetId = targetId,
                rlvaEnabled = rlvaEnabled,
            )
        }
    val maxSitDist = sitReach.maxDistanceMeters
    val sitTooFarByRlva = sitReach.blockedByDistance
    val sitBlockedByRlva = sitReach.blockedByRlva
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme

    val liveObj =
        if (!hit.isAvatar && targetId != null) {
            session.scene.findByFullId(targetId) ?: obj
        } else {
            obj
        }
    val mediaFace = if (!hit.isAvatar) SharedMediaLogic.resolveMediaFace(liveObj, hit.faceIndex) else null
    val mediaImpl =
        if (!hit.isAvatar && targetId != null && mediaFace != null) {
            session.mediaImplFor(targetId, mediaFace.faceIndex)
        } else {
            null
        }
    val props =
        if (!hit.isAvatar) {
            (targetId?.let { propsMap[it] }) ?: session.objectPropertiesFor(obj.localId, targetId)
        } else {
            null
        }
    val ownerId = props?.ownerId ?: obj.ownerId
    val creatorId = props?.creatorId
    val attachRoot = if (!hit.isAvatar) session.scene.attachmentRoot(obj) else null
    val worldActionRoot =
        if (!hit.isAvatar && attachRoot == null) {
            session.scene.root(obj)?.takeUnless { it.isAvatar } ?: obj
        } else {
            obj
        }
    val showWorldInventoryActions = canPerformWorldObjectInventoryActions(obj, attachRoot)

    LaunchedEffect(obj.localId, targetId, hit.isAvatar, isConnected) {
        if (!isConnected) return@LaunchedEffect
        if (!hit.isAvatar) {
            val _ = runConnectedSessionAction(session) {
                session.requestObjectProperties(obj.localId, targetId)
            }
        } else if (targetId != null) {
            val _ = runConnectedSessionAction(session) {
                session.requestAgentName(targetId)
            }
        }
    }
    LaunchedEffect(ownerId, creatorId, isConnected) {
        if (!isConnected) return@LaunchedEffect
        if (ownerId != null) {
            val _ = runConnectedSessionAction(session) {
                session.requestAgentName(ownerId)
            }
        }
        if (creatorId != null) {
            val _ = runConnectedSessionAction(session) {
                session.requestAgentName(creatorId)
            }
        }
    }

    val unnamedObjectLabel = stringResource(R.string.world_unnamed_object)
    val nearbyResidentLabel = stringResource(R.string.world_nearby_resident)
    val touchedObjectMsg = stringResource(R.string.world_action_touched_object)
    val displayName =
        if (hit.isAvatar) {
            if (hideNames) {
                nearbyResidentLabel
            } else {
                targetId?.let { knownNames[it] }?.takeIf { it.isNotBlank() } ?: nearbyResidentLabel
            }
        } else {
            resolveObjectDisplayName(obj, props, knownNames, fallbackLabel = unnamedObjectLabel)
        }
    val ownerName = resolveObjectOwnerName(obj, props, knownNames)

    var showDetails by remember(hit) { mutableStateOf(false) }
    var showMoreActions by remember(hit) { mutableStateOf(false) }
    var showModeration by remember(hit) { mutableStateOf(false) }
    var showRenderOverride by remember(hit) { mutableStateOf(false) }
    var showBuildInventory by remember(hit) { mutableStateOf(false) }
    var showDangerModeration by remember(hit) { mutableStateOf(false) }
    var showBuyConfirm by remember(hit) { mutableStateOf(false) }
    var showDeleteConfirm by remember(hit) { mutableStateOf(false) }
    var showPermanentDeleteDialog by remember(hit) { mutableStateOf(false) }
    var showReturnConfirmDialog by remember(hit) { mutableStateOf(false) }
    var pendingDerenderPermTarget by remember(hit) { mutableStateOf<Pair<UUID, AssetBlacklistType>?>(null) }
    var showEdit by remember(hit) { mutableStateOf(false) }
    var editName by remember(hit, props?.name) { mutableStateOf(props?.name?.ifBlank { displayName } ?: displayName) }
    var editDesc by remember(hit, props?.description) { mutableStateOf(props?.description.orEmpty()) }
    var showProfile by remember(hit) { mutableStateOf(false) }
    var pendingTeleportPrompt by remember(hit) { mutableStateOf<PendingTeleportPrompt?>(null) }
    var statusMsg by remember(hit) { mutableStateOf<String?>(null) }
    val unpackProgress by host.unpackProgress.collectAsState()
    val unpackRunning = unpackProgress is UnpackProgressState.Working
    var trackingUnpack by remember(hit) { mutableStateOf(unpackProgress is UnpackProgressState.Working) }
    LaunchedEffect(unpackProgress, trackingUnpack) {
        if (unpackProgress is UnpackProgressState.Working) {
            trackingUnpack = true
        }
        if (trackingUnpack) {
            worldActionUnpackStatusMessage(unpackProgress)?.let { message ->
                statusMsg = message.asString(context)
            }
        }
    }

    DisposableEffect(host.worldInput) {
        onDispose {
            host.worldInput.textInputFocused = false
        }
    }

    val density = LocalDensity.current
    val windowHeightDp = with(density) { LocalWindowInfo.current.containerSize.height.toDp() }
    val maxSheetHeight = computeWorldActionSheetMaxHeight(windowHeightDp)

    ThemedToolPanel(
        title = displayName,
        subtitle =
        if (hit.isAvatar) {
            stringResource(R.string.world_action_sheet_resident_distance, LocaleFormatters.formatDecimal(hit.distance, decimals = 1))
        } else if (props?.isForSale == true) {
            stringResource(
                R.string.world_action_sheet_object_subtitle_for_sale,
                ownerName,
                LocaleFormatters.formatDecimal(hit.distance, decimals = 1),
                props.salePrice,
                props.saleTypeLabel,
            )
        } else {
            stringResource(
                R.string.world_action_sheet_object_subtitle,
                ownerName,
                LocaleFormatters.formatDecimal(hit.distance, decimals = 1),
            )
        },
        accentColor = if (hit.isAvatar) cs.secondary else cs.primary,
        onClose = onDismiss,
        modifier = modifier
            .heightIn(max = maxSheetHeight)
            .testTag("world_action_sheet"),
    ) {
        Column(
            modifier =
            Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!isConnected) {
                SimulatorReconnectingBanner(testTag = "world_action_reconnecting_banner")
            }
            if (!obj.text.isNullOrBlank()) {
                Text(
                    text = obj.text.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 2,
                )
            }

            if (hit.isAvatar) {
                val avatarPrimaryActions = buildList<@Composable () -> Unit> {
                    if (targetId != null) {
                        add {
                            ThemedHudChip(
                                label = stringResource(R.string.social_people_profile),
                                icon = Icons.Filled.Person,
                                onClick = { showProfile = true },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_profile"),
                            )
                        }
                        add {
                            ThemedHudChip(
                                label = stringResource(R.string.world_minimap_callout_im),
                                icon = Icons.AutoMirrored.Filled.Chat,
                                onClick = {
                                    host.imTarget.value = targetId to displayName
                                    onDismiss()
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_im"),
                            )
                        }
                        add {
                            ThemedHudChip(
                                label = stringResource(R.string.social_profile_extras_offer_tp),
                                icon = Icons.Filled.TravelExplore,
                                onClick = {
                                    pendingTeleportPrompt = PendingTeleportPrompt(targetId, displayName, TeleportMessageMode.OFFER, session.friends.value.any { it.id == targetId })
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_offer_tp"),
                            )
                        }
                        add {
                            ThemedHudChip(
                                label = stringResource(R.string.social_profile_extras_add_friend),
                                icon = Icons.Filled.PersonAdd,
                                onClick = {
                                    if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                                            session.sendFriendRequest(targetId)
                                        }
                                    ) {
                                        statusMsg = context.getString(R.string.world_action_status_friend_request_sent)
                                    }
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_add_friend"),
                            )
                        }
                        if (targetId != session.selfId) {
                            add {
                                ThemedHudChip(
                                    label = stringResource(R.string.world_area_search_action_pay),
                                    icon = Icons.Filled.AttachMoney,
                                    onClick = {
                                        host.openPaymentModal(PaymentTarget.Resident(targetId, displayName))
                                    },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_pay"),
                                )
                            }
                        }
                    }
                    add {
                        ThemedHudChip(
                            label = stringResource(R.string.world_shared_media_action_focus),
                            icon = Icons.Filled.CenterFocusStrong,
                            onClick = {
                                onFocusCamera(
                                    CameraFocusTarget(
                                        fallbackPosition = hit.worldPoint,
                                        localId = obj.localId,
                                        fullId = targetId,
                                        displayName = displayName,
                                    ),
                                )
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_focus"),
                        )
                    }
                    add {
                        ThemedHudChip(
                            label = stringResource(R.string.world_world_action_beacon),
                            icon = Icons.Filled.Explore,
                            onClick = {
                                host.setActiveBeacon(WorldBeacon(displayName, hit.worldPoint, obj.localId))
                                statusMsg = context.getString(R.string.world_action_status_beacon_set)
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_beacon"),
                        )
                    }
                }
                val topAvatarActions = avatarPrimaryActions.take(MAX_PRIMARY_ACTIONS)
                val overflowAvatarActions = avatarPrimaryActions.drop(MAX_PRIMARY_ACTIONS)

                ThemedSectionTitle(stringResource(R.string.world_action_section_interact))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.testTag("world_action_primary_row"),
                ) {
                    for (action in topAvatarActions) {
                        action()
                    }
                }

                if (overflowAvatarActions.isNotEmpty()) {
                    WorldActionAccordionSection(
                        title = stringResource(R.string.world_action_section_more_actions),
                        icon = Icons.Filled.MoreHoriz,
                        count = overflowAvatarActions.size,
                        expanded = showMoreActions,
                        onToggle = { showMoreActions = !showMoreActions },
                        modifier = Modifier.testTag("world_action_accordion_more_actions"),
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            for (action in overflowAvatarActions) {
                                action()
                            }
                        }
                    }
                }

                if (targetId != null && targetId != session.selfId) {
                    WorldActionAccordionSection(
                        title = stringResource(R.string.world_action_section_moderation),
                        icon = Icons.Filled.Shield,
                        count = 4,
                        expanded = showModeration,
                        onToggle = { showModeration = !showModeration },
                        isDanger = true,
                        modifier = Modifier.testTag("world_action_accordion_moderation"),
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val isMuted = targetId in mutedIds
                            ThemedHudChip(
                                label = if (isMuted) {
                                    stringResource(R.string.chat_action_unblock)
                                } else {
                                    stringResource(R.string.shell_more_block)
                                },
                                icon = Icons.Filled.Block,
                                accent = if (isMuted) cs.primary else cs.error,
                                onClick = {
                                    if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                                            if (isMuted) {
                                                session.unmuteEntity(targetId, displayName)
                                            } else {
                                                session.muteEntity(targetId, displayName, isObject = false)
                                            }
                                        }
                                    ) {
                                        statusMsg = context.getString(if (isMuted) R.string.world_action_resident_unblocked else R.string.world_action_resident_blocked)
                                    }
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_mute"),
                            )
                            ThemedHudChip(
                                label = stringResource(R.string.world_action_derender_temp),
                                icon = Icons.Filled.VisibilityOff,
                                onClick = {
                                    if (host.derenderTemporary(targetId, displayName, AssetBlacklistType.AVATAR)) {
                                        onDismiss()
                                    }
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_derender_temp"),
                            )
                            ThemedHudChip(
                                label = stringResource(R.string.world_action_derender_perm),
                                icon = Icons.Filled.VisibilityOff,
                                accent = cs.error,
                                onClick = {
                                    pendingDerenderPermTarget = targetId to AssetBlacklistType.AVATAR
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_derender_perm"),
                            )
                            ThemedHudChip(
                                label = stringResource(R.string.report_abuse_title),
                                icon = Icons.Filled.Flag,
                                accent = cs.error,
                                onClick = {
                                    host.openAbuseReport(
                                        ViewerHost.AbuseReportTarget(
                                            abuserId = targetId,
                                            abuserName = displayName,
                                            position = hit.worldPoint,
                                        ),
                                    )
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_report_abuse"),
                            )
                        }
                    }
                }

                if (targetId != null) {
                    val arcLabel =
                        avatarComplexity?.let {
                            "ARC ${it.score} · ${it.attachmentCount} attachments" +
                                if (it.isJellyDoll) " (JellyDoll)" else ""
                        } ?: stringResource(R.string.world_action_section_render_override)
                    WorldActionAccordionSection(
                        title = arcLabel,
                        icon = Icons.Filled.Tune,
                        count = 3,
                        expanded = showRenderOverride,
                        onToggle = { showRenderOverride = !showRenderOverride },
                        modifier = Modifier.testTag("world_action_accordion_render_override"),
                    ) {
                        val curOverride = overrides[targetId] ?: AvatarRenderOverride.AUTO
                        Row(
                            modifier = Modifier.selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for ((ov, lbl) in listOf(
                                AvatarRenderOverride.AUTO to "Auto",
                                AvatarRenderOverride.ALWAYS_RENDER to "Always Render",
                                AvatarRenderOverride.ALWAYS_JELLYDOLL to "JellyDoll",
                            )) {
                                ThemedChip(
                                    selected = curOverride == ov,
                                    onClick = { host.setAvatarOverride(targetId, ov) },
                                    label = { Text(lbl) },
                                    modifier = Modifier.testTag("avatar_override_${ov.name.lowercase()}"),
                                )
                            }
                        }
                    }
                }
            } else {
                val touchLabel = props?.touchName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.world_action_touch_fallback)
                val sitLabel = props?.sitName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.world_world_sit)

                if (mediaFace != null) {
                    WorldActionSharedMediaBanner(
                        mediaFace = mediaFace,
                        mediaImpl = mediaImpl,
                        onOpen = { onOpenSharedMedia(hit, mediaFace.faceIndex) },
                    )
                }

                val objectPrimaryActions = buildList<@Composable () -> Unit> {
                    if (mediaFace != null) {
                        add {
                            ThemedHudChip(
                                label = stringResource(R.string.world_shared_media_chip_label),
                                icon = Icons.Filled.OndemandVideo,
                                active = true,
                                accent = cs.primary,
                                onClick = { onOpenSharedMedia(hit, mediaFace.faceIndex) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_media"),
                            )
                        }
                    }
                    add {
                        ThemedHudChip(
                            label = touchLabel,
                            icon = Icons.Filled.TouchApp,
                            enabled = !touchBlockedByRlva,
                            stateDescription = if (touchBlockedByRlva) stringResource(R.string.world_action_sheet_blocked_by_rlva) else null,
                            onClick = {
                                if (touchBlockedByRlva) {
                                    statusMsg = context.rlvaReachBlockedMessage(rlvaTouchBlockedNotice(maxTouchDist))
                                } else if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                                        session.touchObject(obj.localId, hit.faceIndex, hit.worldPoint, hit.uv, hit.st, hit.normal, hit.binormal)
                                    }
                                ) {
                                    statusMsg = touchedObjectMsg
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_touch"),
                        )
                    }
                    add {
                        ThemedHudChip(
                            label = stringResource(R.string.world_action_scan_sign),
                            icon = Icons.Filled.DocumentScanner,
                            onClick = { onScanSign(hit) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_scan_sign"),
                        )
                    }
                    if (isSeated) {
                        add {
                            ThemedHudChip(
                                label = stringResource(R.string.world_world_action_stand),
                                icon = Icons.Filled.EventSeat,
                                active = true,
                                accent = cs.tertiary,
                                onClick = {
                                    var ok = false
                                    if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                                            ok = session.standUp()
                                        }
                                    ) {
                                        statusMsg = context.getString(if (ok) R.string.world_action_standing_up else R.string.world_action_stand_blocked_rlva)
                                    }
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_stand"),
                            )
                        }
                    }
                    if (targetId != null) {
                        add {
                            ThemedHudChip(
                                label = sitLabel,
                                icon = Icons.Filled.EventSeat,
                                enabled = !sitBlockedByRlva,
                                stateDescription = if (sitBlockedByRlva) stringResource(R.string.world_rlva_locked_state) else null,
                                onClick = {
                                    if (sitBlockedByRlva) {
                                        statusMsg = if (sitTooFarByRlva) {
                                            context.rlvaReachBlockedMessage(rlvaSitBlockedNotice(maxSitDist))
                                        } else {
                                            context.getString(R.string.world_action_sit_blocked_rlva)
                                        }
                                    } else {
                                        var ok = false
                                        if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                                                val sitOffset = WorldPicker.localSitOffset(hit, session.scene)
                                                ok = session.sitOn(targetId, sitOffset)
                                            }
                                        ) {
                                            statusMsg = if (ok) context.getString(R.string.world_action_sitting_on, displayName) else context.getString(R.string.world_action_sit_blocked_rlva)
                                        }
                                    }
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_sit"),
                            )
                        }
                    }
                    if (props?.isForSale == true) {
                        add {
                            ThemedHudChip(
                                label = stringResource(R.string.world_action_buy_linden_price, props.salePrice),
                                icon = Icons.Filled.ShoppingCart,
                                accent = cs.secondary,
                                checked = showBuyConfirm,
                                onClick = {
                                    showBuyConfirm = !showBuyConfirm
                                    showDetails = false
                                    showEdit = false
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_buy"),
                            )
                        }
                    }
                    if (targetId != null) {
                        add {
                            ThemedHudChip(
                                label = stringResource(R.string.world_area_search_action_pay),
                                icon = Icons.Filled.AttachMoney,
                                onClick = {
                                    showDetails = false
                                    showBuyConfirm = false
                                    showDeleteConfirm = false
                                    showEdit = false
                                    host.openPaymentModal(
                                        PaymentTarget.InWorldObject(
                                            id = targetId,
                                            name = displayName,
                                            localId = obj.localId,
                                            ownerId = ownerId?.takeIf { it != UUID(0, 0) } ?: obj.ownerId,
                                        ),
                                    )
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_pay"),
                            )
                        }
                    }
                    add {
                        ThemedHudChip(
                            label = stringResource(R.string.world_shared_media_action_focus),
                            icon = Icons.Filled.CenterFocusStrong,
                            onClick = {
                                onFocusCamera(
                                    CameraFocusTarget(
                                        fallbackPosition = hit.worldPoint,
                                        localId = obj.localId,
                                        fullId = targetId,
                                        displayName = displayName,
                                    ),
                                )
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_focus"),
                        )
                    }
                    add {
                        ThemedHudChip(
                            label = stringResource(R.string.world_world_action_beacon),
                            icon = Icons.Filled.Explore,
                            onClick = {
                                host.setActiveBeacon(WorldBeacon(displayName, hit.worldPoint, obj.localId))
                                statusMsg = context.getString(R.string.world_action_status_beacon_set)
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_beacon"),
                        )
                    }
                }
                val topObjectActions = objectPrimaryActions.take(MAX_PRIMARY_ACTIONS)
                val overflowObjectActions = objectPrimaryActions.drop(MAX_PRIMARY_ACTIONS)

                ThemedSectionTitle(stringResource(R.string.theme_studio_token_pri))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.testTag("world_action_primary_row"),
                ) {
                    for (action in topObjectActions) {
                        action()
                    }
                }
                if (!isSeated && targetId != null && sitBlockedByRlva) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.testTag("world_action_sit_rlva_notice"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Block,
                            contentDescription = null,
                            tint = cs.tertiary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = if (sitTooFarByRlva && maxSitDist != null) {
                                stringResource(R.string.world_action_sit_blocked_rlva_max, maxSitDist)
                            } else {
                                stringResource(R.string.world_action_sit_blocked_rlva)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.tertiary,
                        )
                    }
                }

                if (overflowObjectActions.isNotEmpty()) {
                    WorldActionAccordionSection(
                        title = stringResource(R.string.world_action_section_more_actions),
                        icon = Icons.Filled.MoreHoriz,
                        count = overflowObjectActions.size,
                        expanded = showMoreActions,
                        onToggle = { showMoreActions = !showMoreActions },
                        modifier = Modifier.testTag("world_action_accordion_more_actions"),
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            for (action in overflowObjectActions) {
                                action()
                            }
                        }
                    }
                }

                val selfAvatarLocalId = session.selfId?.let { session.scene.findByFullId(it)?.localId }
                val isWornAttachment = isLocalWornAttachment(attachRoot, selfAvatarLocalId)
                val canAttach = !isWornAttachment && canAttachWorldObject(obj, attachRoot, ownerId, session.selfId)
                val buildInventoryCount =
                    3 + (if (isWornAttachment || canAttach) 1 else 0) + (if (showWorldInventoryActions) 3 else 0)

                WorldActionAccordionSection(
                    title = stringResource(R.string.world_action_section_build_inventory),
                    icon = Icons.Filled.Build,
                    count = buildInventoryCount,
                    expanded = showBuildInventory,
                    onToggle = { showBuildInventory = !showBuildInventory },
                    modifier = Modifier.testTag("world_action_accordion_build_inventory"),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemedHudChip(
                            label = stringResource(R.string.world_places_action_edit),
                            icon = Icons.Filled.Edit,
                            checked = showEdit,
                            onClick = {
                                showEdit = !showEdit
                                showDetails = false
                                showBuyConfirm = false
                                showDeleteConfirm = false
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_edit"),
                        )
                        ThemedHudChip(
                            label = stringResource(R.string.world_action_build_chip),
                            icon = Icons.Filled.Build,
                            onClick = { onOpenBuildStudio(hit, BuildStudioTab.OBJECT) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_build"),
                        )
                        ThemedHudChip(
                            label = stringResource(R.string.world_build_studio_tab_contents),
                            icon = Icons.Filled.Code,
                            onClick = { onOpenBuildStudio(hit, BuildStudioTab.CONTENTS) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_contents"),
                        )
                        if (isWornAttachment) {
                            ThemedHudChip(
                                label = stringResource(R.string.world_hud_action_detach),
                                icon = Icons.Filled.RemoveCircleOutline,
                                accent = cs.secondary,
                                onClick = {
                                    var ok = false
                                    if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                                            ok = session.detachSceneObject(attachRoot!!.localId)
                                        }
                                    ) {
                                        if (ok) {
                                            onDismiss()
                                        } else {
                                            statusMsg = context.getString(R.string.world_action_status_detach_blocked_rlva)
                                        }
                                    }
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_detach"),
                            )
                        } else if (canAttach) {
                            ThemedHudChip(
                                label = stringResource(R.string.notecard_attach_picker_attach),
                                icon = Icons.Filled.Checkroom,
                                onClick = {
                                    var ok = false
                                    if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                                            ok = session.attachWorldObject(worldActionRoot.localId, attachmentPt = 0, add = true)
                                        }
                                    ) {
                                        statusMsg = if (ok) context.getString(R.string.world_action_attached_object, displayName) else context.getString(R.string.world_action_attach_blocked_rlva)
                                    }
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_attach"),
                            )
                        }
                        if (showWorldInventoryActions) {
                            ThemedHudChip(
                                label = stringResource(R.string.world_action_unpack_chip),
                                icon = Icons.Filled.Unarchive,
                                enabled = !unpackRunning,
                                onClick = {
                                    if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                                            trackingUnpack = true
                                            val unpackDisplayName = if (worldActionRoot.localId != obj.localId) {
                                                val rootProps = (worldActionRoot.fullId?.let { propsMap[it] })
                                                    ?: session.objectPropertiesFor(worldActionRoot.localId, worldActionRoot.fullId)
                                                rootProps?.name?.takeIf { it.isNotBlank() } ?: displayName
                                            } else {
                                                displayName
                                            }
                                            onUnpackRezzedObject(worldActionRoot, unpackDisplayName)
                                        }
                                    ) {
                                        worldActionUnpackStatusMessage(host.unpackProgress.value)?.let { message ->
                                            statusMsg = message.asString(context)
                                        }
                                    }
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_unpack"),
                            )
                            ThemedHudChip(
                                label = stringResource(R.string.world_action_take_chip),
                                icon = Icons.Filled.Inventory2,
                                onClick = {
                                    if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                                            session.takeObject(worldActionRoot.localId)
                                        }
                                    ) {
                                        statusMsg = context.getString(R.string.world_action_status_take_sent)
                                    }
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_take"),
                            )
                            ThemedHudChip(
                                label = stringResource(R.string.world_action_take_copy_chip),
                                icon = Icons.Filled.ContentCopy,
                                onClick = {
                                    if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                                            session.takeCopyObject(worldActionRoot.localId)
                                        }
                                    ) {
                                        statusMsg = context.getString(R.string.world_action_status_take_copy_sent)
                                    }
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_take_copy"),
                            )
                        }
                    }
                }

                val derenderRoot =
                    attachRoot ?: session.scene.root(obj)?.takeUnless { it.isAvatar } ?: obj
                val derenderTargetId = derenderRoot.fullId ?: targetId
                val canDerenderObject = targetId != null && derenderTargetId != null && derenderTargetId != session.selfId
                val dangerModerationCount =
                    (if (showWorldInventoryActions) 2 else 0) +
                        (if (targetId != null) 1 else 0) +
                        (if (canDerenderObject) 2 else 0) +
                        1

                WorldActionAccordionSection(
                    title = stringResource(R.string.world_action_section_danger_moderation),
                    icon = Icons.Filled.Warning,
                    count = dangerModerationCount,
                    expanded = showDangerModeration,
                    onToggle = { showDangerModeration = !showDangerModeration },
                    isDanger = true,
                    modifier = Modifier.testTag("world_action_accordion_danger_moderation"),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (showWorldInventoryActions) {
                            ThemedHudChip(
                                label = stringResource(R.string.world_confirm_return_action),
                                icon = Icons.AutoMirrored.Filled.Undo,
                                accent = cs.error,
                                onClick = {
                                    showDetails = false
                                    showBuyConfirm = false
                                    showDeleteConfirm = false
                                    showEdit = false
                                    showReturnConfirmDialog = true
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_return"),
                            )
                            ThemedHudChip(
                                label = stringResource(R.string.world_places_action_delete),
                                icon = Icons.Filled.Delete,
                                checked = showDeleteConfirm,
                                accent = cs.error,
                                onClick = {
                                    showDeleteConfirm = !showDeleteConfirm
                                    if (showDeleteConfirm) {
                                        showDetails = false
                                        showBuyConfirm = false
                                        showEdit = false
                                    }
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_delete"),
                            )
                        }
                        if (targetId != null) {
                            val isMuted = targetId in mutedIds
                            ThemedHudChip(
                                label = if (isMuted) {
                                    stringResource(R.string.chat_action_unblock)
                                } else {
                                    stringResource(R.string.shell_more_block)
                                },
                                icon = Icons.Filled.Block,
                                accent = if (isMuted) cs.primary else cs.error,
                                onClick = {
                                    if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                                            if (isMuted) {
                                                session.unmuteEntity(targetId, displayName)
                                            } else {
                                                session.muteEntity(targetId, displayName, isObject = true)
                                            }
                                        }
                                    ) {
                                        statusMsg = context.getString(if (isMuted) R.string.world_action_object_unblocked else R.string.world_action_object_blocked)
                                    }
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_mute"),
                            )
                            if (canDerenderObject) {
                                ThemedHudChip(
                                    label = stringResource(R.string.world_action_derender_temp),
                                    icon = Icons.Filled.VisibilityOff,
                                    onClick = {
                                        if (host.derenderTemporary(derenderTargetId, displayName, AssetBlacklistType.OBJECT)) {
                                            onDismiss()
                                        }
                                    },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_derender_temp"),
                                )
                                ThemedHudChip(
                                    label = stringResource(R.string.world_action_derender_perm),
                                    icon = Icons.Filled.VisibilityOff,
                                    accent = cs.error,
                                    onClick = {
                                        pendingDerenderPermTarget = derenderTargetId to AssetBlacklistType.OBJECT
                                    },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_derender_perm"),
                                )
                            }
                        }
                        ThemedHudChip(
                            label = stringResource(R.string.report_abuse_title),
                            icon = Icons.Filled.Flag,
                            accent = cs.error,
                            onClick = {
                                val resolvedOwnerId = ownerId?.takeUnless {
                                    it.mostSignificantBits == 0L && it.leastSignificantBits == 0L
                                }
                                host.openAbuseReport(
                                    ViewerHost.AbuseReportTarget(
                                        abuserId = resolvedOwnerId,
                                        abuserName = ownerName.takeUnless { it == "—" },
                                        objectId = targetId,
                                        objectName = displayName,
                                        position = hit.worldPoint,
                                    ),
                                )
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_report_abuse"),
                        )
                    }
                }

                WorldActionAccordionSection(
                    title = stringResource(R.string.world_action_section_details),
                    icon = Icons.Filled.Info,
                    expanded = showDetails,
                    onToggle = {
                        showDetails = !showDetails
                        if (showDetails) {
                            showBuyConfirm = false
                            showDeleteConfirm = false
                            showEdit = false
                            val _ = runConnectedSessionAction(session) {
                                session.requestObjectProperties(obj.localId, targetId, force = props == null)
                            }
                        }
                    },
                    modifier = Modifier.testTag("world_action_accordion_details"),
                ) {
                    var detailsCostState by remember(obj.localId, targetId) {
                        mutableStateOf<ResourceLoadState<ObjectCostData>>(
                            liveObj.costData?.let { ResourceLoadState.Loaded(it) }
                                ?: if (!isConnected || !hasObjectCostCap) {
                                    ResourceLoadState.Unavailable
                                } else {
                                    ResourceLoadState.Idle
                                },
                        )
                    }
                    fun refreshDetailsCost() {
                        if (!isConnected || !hasObjectCostCap || targetId == null) {
                            detailsCostState = liveObj.costData?.let { ResourceLoadState.Loaded(it) }
                                ?: ResourceLoadState.Unavailable
                            return
                        }
                        detailsCostState = ResourceLoadState.Loading
                        scope.launch {
                            detailsCostState = try {
                                session.requestObjectCostResult(targetId).toResourceLoadState(context)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                ResourceLoadState.Error(e.toUserFacingError(context))
                            }
                        }
                    }
                    LaunchedEffect(obj.localId, targetId, isConnected, hasObjectCostCap) {
                        val cached = liveObj.costData
                        if (cached != null) {
                            detailsCostState = ResourceLoadState.Loaded(cached)
                            return@LaunchedEffect
                        }
                        if (!isConnected || !hasObjectCostCap || targetId == null) {
                            detailsCostState = ResourceLoadState.Unavailable
                            return@LaunchedEffect
                        }
                        detailsCostState = ResourceLoadState.Loading
                        detailsCostState = try {
                            session.requestObjectCostResult(targetId).toResourceLoadState(context)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            ResourceLoadState.Error(e.toUserFacingError(context))
                        }
                    }
                    val creatorName =
                        creatorId?.let { id ->
                            if (id.mostSignificantBits == 0L && id.leastSignificantBits == 0L) {
                                "—"
                            } else {
                                knownNames[id]?.takeIf { it.isNotBlank() } ?: "—"
                            }
                        } ?: "—"
                    ObjectDetailsSummary(
                        hit = hit,
                        props = props,
                        ownerName = ownerName,
                        creatorName = creatorName,
                        mediaFace = mediaFace,
                        mediaImpl = mediaImpl,
                        costState = detailsCostState,
                        onRefreshCost = ::refreshDetailsCost,
                        onEditPermissions = { onOpenBuildStudio(hit, BuildStudioTab.PERMISSIONS) },
                    )
                    val validOwnerId = ownerId?.takeUnless { it.mostSignificantBits == 0L && it.leastSignificantBits == 0L }
                    val validCreatorId =
                        creatorId?.takeUnless {
                            it.mostSignificantBits == 0L &&
                                it.leastSignificantBits == 0L
                        }
                    if (validOwnerId != null || validCreatorId != null) {
                        WorldDetailsProfileButtons(
                            host = host,
                            validOwnerId = validOwnerId,
                            ownerName = ownerName,
                            validCreatorId = validCreatorId,
                            creatorName = creatorName,
                        )
                    }
                }
            }

            // Dedicated purchase preview modal
            if (showBuyConfirm && props != null && props.isForSale && !hit.isAvatar) {
                val buyHit = resolveLinksetRootHit(session.scene, hit, liveObj)
                val buyTargetId = buyHit.fullId ?: buyHit.obj.fullId
                val buyProps = (
                    buyTargetId?.let { propsMap[it] }
                        ?: session.objectPropertiesFor(buyHit.obj.localId, buyTargetId)
                    )
                    ?.takeIf { it.isForSale }
                    ?: props
                val buyDisplayName = if (buyHit.obj.localId == hit.obj.localId) {
                    displayName
                } else {
                    resolveObjectDisplayName(buyHit.obj, buyProps, knownNames)
                }
                ObjectBuySheet(
                    host = host,
                    hit = buyHit,
                    props = buyProps,
                    displayName = buyDisplayName,
                    onDismiss = { showBuyConfirm = false },
                    onPurchased = { msg ->
                        statusMsg = msg
                        showBuyConfirm = false
                    },
                )
            }

            // Inline Delete confirmation drawer
            if (showDeleteConfirm && !hit.isAvatar && showWorldInventoryActions) {
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                Surface(
                    color = cs.opaqueContainerColors(ContainerTone.ERROR).container,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth().testTag("world_delete_confirm_drawer"),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(R.string.world_world_action_delete_title, displayName),
                            style = MaterialTheme.typography.titleSmall,
                            color = cs.onErrorContainer,
                        )
                        Text(
                            stringResource(R.string.world_world_action_delete_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onErrorContainer,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ThemedButton(
                                onClick = {
                                    showDeleteConfirm = false
                                    if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                                            session.trashObject(worldActionRoot.localId)
                                        }
                                    ) {
                                        statusMsg = context.getString(R.string.world_action_status_move_to_trash_sent)
                                        onDismiss()
                                    }
                                },
                                modifier =
                                Modifier
                                    .defaultMinSize(
                                        minHeight = 48.dp,
                                    ).testTag("world_delete_move_to_trash"),
                            ) { Text(stringResource(R.string.world_world_action_move_to_trash)) }
                            ThemedButton(
                                onClick = {
                                    showDeleteConfirm = false
                                    showPermanentDeleteDialog = true
                                },
                                colors =
                                ButtonDefaults.buttonColors(
                                    containerColor = cs.error,
                                    contentColor = cs.onError,
                                ),
                                modifier =
                                Modifier
                                    .defaultMinSize(
                                        minHeight = 48.dp,
                                    ).testTag("world_delete_permanently"),
                            ) { Text(stringResource(R.string.world_world_action_delete_permanently)) }
                            ThemedButton(
                                onClick = { showDeleteConfirm = false },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_delete_cancel"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) { Text(stringResource(R.string.world_world_action_cancel)) }
                        }
                    }
                }
            }

            // Inline Object Name & Description edit section
            if (showEdit && !hit.isAvatar) {
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                ThemedSectionTitle(stringResource(R.string.world_action_section_name_description))
                ThemedTextField(
                    value = editName,
                    onValueChange = { editName = it.take(63) },
                    label = { Text(stringResource(R.string.world_world_action_object_name)) },
                    singleLine = true,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("world_edit_name_input"),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedTextField(
                        value = editDesc,
                        onValueChange = { editDesc = it.take(127) },
                        label = { Text(stringResource(R.string.world_build_studio_description)) },
                        singleLine = true,
                        modifier =
                        Modifier
                            .weight(1f)
                            .worldTextInputFocus(host.worldInput)
                            .testTag("world_edit_desc_input"),
                    )
                    ThemedButton(
                        onClick = {
                            if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                                    session.renameObject(obj.localId, editName, editDesc)
                                }
                            ) {
                                statusMsg = context.getString(R.string.world_action_status_updated_name_desc)
                                showEdit = false
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_edit_save_meta"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) { Text(stringResource(R.string.world_world_action_save_info)) }
                }
            }

            statusMsg?.let {
                val isUnpackAlert = trackingUnpack && (
                    it == (unpackProgress as? UnpackProgressState.Error)?.reason?.asString() ||
                        it == (unpackProgress as? UnpackProgressState.Unconfirmed)?.reason?.asString()
                    )
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isUnpackAlert) cs.error else cs.primary,
                    modifier = Modifier.linkpointPoliteStatus(),
                )
            }
        }
    }

    if (showPermanentDeleteDialog && !hit.isAvatar && showWorldInventoryActions) {
        ConfirmDestructiveDialog(
            title = stringResource(R.string.world_confirm_delete_object_title),
            message = stringResource(R.string.world_confirm_delete_object_message, displayName),
            confirmLabel = stringResource(R.string.world_confirm_delete_action),
            onConfirm = {
                showPermanentDeleteDialog = false
                if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                        session.deleteObject(worldActionRoot.localId)
                    }
                ) {
                    onDismiss()
                }
            },
            onDismiss = { showPermanentDeleteDialog = false },
            confirmTestTag = "world_action_delete_confirm",
        )
    }

    if (showReturnConfirmDialog && !hit.isAvatar && showWorldInventoryActions) {
        ConfirmDestructiveDialog(
            title = stringResource(R.string.world_confirm_return_object_title),
            message = stringResource(R.string.world_confirm_return_object_message, displayName),
            confirmLabel = stringResource(R.string.world_confirm_return_action),
            onConfirm = {
                showReturnConfirmDialog = false
                if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                        session.returnObject(worldActionRoot.localId)
                    }
                ) {
                    statusMsg = context.getString(R.string.world_action_status_return_sent)
                }
            },
            onDismiss = { showReturnConfirmDialog = false },
            confirmTestTag = "world_action_return_confirm",
        )
    }

    WorldActionDerenderConfirmDialog(
        pendingDerenderPermTarget = pendingDerenderPermTarget,
        displayName = displayName,
        onConfirm = { derenderId, blacklistType ->
            pendingDerenderPermTarget = null
            if (host.derenderPermanent(derenderId, displayName, blacklistType)) onDismiss()
        },
        onDismiss = { pendingDerenderPermTarget = null },
    )

    if (showProfile && targetId != null) {
        ProfileDialog(host = host, id = targetId, name = displayName, onDismiss = { showProfile = false })
    }
    WorldActionTeleportPromptHost(host, pendingTeleportPrompt, disconnectedMsg, { statusMsg = it }) { pendingTeleportPrompt = null }
}

@Composable
private fun WorldActionTeleportPromptHost(
    host: ViewerHost,
    prompt: PendingTeleportPrompt?,
    disconnectedMsg: String,
    onStatus: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    prompt?.let { active ->
        HostTeleportMessageDialog(
            host = host,
            prompt = active,
            onConfirm = { msg ->
                onDismiss()
                if (runConnectedSessionAction(host.session, disconnectedMsg, onStatus) {
                        host.session.offerTeleport(active.targetId, msg)
                    }
                ) {
                    onStatus(context.getString(R.string.world_action_status_tp_offer_sent))
                }
            },
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun WorldActionDerenderConfirmDialog(
    pendingDerenderPermTarget: Pair<UUID, AssetBlacklistType>?,
    displayName: String,
    onConfirm: (UUID, AssetBlacklistType) -> Unit,
    onDismiss: () -> Unit,
) {
    pendingDerenderPermTarget?.let { (derenderId, blacklistType) ->
        ConfirmDestructiveDialog(
            title = stringResource(R.string.world_confirm_derender_perm_title),
            message = stringResource(R.string.world_confirm_derender_perm_message, displayName),
            confirmLabel = stringResource(R.string.world_confirm_derender_perm_action),
            onConfirm = { onConfirm(derenderId, blacklistType) },
            onDismiss = onDismiss,
            confirmTestTag = "world_action_derender_perm_confirm",
        )
    }
}

@Composable
internal fun ObjectDetailsSummary(
    hit: PickHit,
    props: ObjectPropertiesInfo?,
    ownerName: String,
    creatorName: String = "—",
    mediaFace: SharedMediaLogic.ResolvedMediaFace? = null,
    mediaImpl: ObjectMediaPlayback.MediaImplState? = null,
    costState: ResourceLoadState<ObjectCostData>? = null,
    onRefreshCost: (() -> Unit)? = null,
    onEditPermissions: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val obj = hit.obj
    val targetId = hit.fullId ?: obj.fullId
    var showWeightsBreakdown by remember(obj.localId, targetId) { mutableStateOf(false) }
    val resolvedMedia = mediaFace ?: SharedMediaLogic.resolveMediaFace(obj, hit.faceIndex)
    val description = props?.description?.takeIf { it.isNotBlank() } ?: "—"
    val kind =
        objectGeometryKindLabel(
            obj,
            genericLabel = stringResource(R.string.world_object_kind_object),
            treeLabel = stringResource(R.string.world_object_kind_tree),
            grassLabel = stringResource(R.string.world_object_kind_grass),
            meshLabel = stringResource(R.string.world_object_kind_mesh),
            sculptLabel = stringResource(R.string.world_object_kind_sculpt),
            primLabel = stringResource(R.string.world_object_kind_prim),
        )
    val permModifyLabel = stringResource(R.string.world_build_studio_perm_modify)
    val permCopyLabel = stringResource(R.string.world_build_studio_perm_copy)
    val permTransferLabel = stringResource(R.string.world_build_studio_perm_transfer)
    val permNoneLabel = stringResource(R.string.world_object_perm_none)
    val traitChildOf = stringResource(R.string.world_object_trait_child_of, obj.parentId)
    val traitRoot = stringResource(R.string.world_object_trait_root)
    val traitParticles = stringResource(R.string.world_object_trait_particles)
    val traitLight = stringResource(R.string.world_object_trait_light)
    val traitAnimesh = stringResource(R.string.world_object_trait_animesh)
    val traitSharedMedia = stringResource(R.string.world_object_trait_shared_media)
    val traitForSale =
        if (props?.isForSale == true) {
            stringResource(
                R.string.world_object_trait_for_sale,
                LocaleFormatters.isolateLtr("L$${props.salePrice}"),
                props.saleTypeLabel,
            )
        } else {
            null
        }
    val traits =
        buildList {
            if (obj.parentId != 0L) add(traitChildOf) else add(traitRoot)
            if (obj.particles != null) add(traitParticles)
            if (obj.light != null) add(traitLight)
            if (obj.isAnimesh) add(traitAnimesh)
            if (resolvedMedia != null) add(traitSharedMedia)
            if (traitForSale != null) add(traitForSale)
        }.joinToString(" · ")

    Column(
        modifier = Modifier.fillMaxWidth().testTag("world_object_details_section"),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        DetailRow(stringResource(R.string.world_object_detail_description), description)
        DetailRow(stringResource(R.string.world_object_detail_owner), ownerName)
        DetailRow(stringResource(R.string.world_object_detail_creator), creatorName)
        if (props != null) {
            DetailRow(
                stringResource(R.string.world_object_detail_your_perms),
                formatPermMask(props.ownerMask, permModifyLabel, permCopyLabel, permTransferLabel, permNoneLabel),
            )
            DetailRow(
                stringResource(R.string.world_object_detail_next_owner),
                formatPermMask(props.nextOwnerMask, permModifyLabel, permCopyLabel, permTransferLabel, permNoneLabel),
            )
            if (onEditPermissions != null) {
                ThemedButton(
                    onClick = onEditPermissions,
                    modifier =
                    Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("world_details_edit_permissions"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Text(stringResource(R.string.world_build_studio_edit_permissions))
                }
            }
            DetailRow(
                stringResource(R.string.world_object_detail_sale),
                if (props.isForSale) "${props.saleTypeLabel} — ${LocaleFormatters.isolateLtr("L$${props.salePrice}")}" else stringResource(R.string.world_object_detail_not_for_sale),
            )
        }
        DetailRow(
            stringResource(R.string.world_object_detail_distance),
            stringResource(
                R.string.world_unit_meters_format,
                LocaleFormatters.formatDecimal(hit.distance, decimals = 2),
            ),
        )
        DetailRow(
            stringResource(R.string.world_object_detail_hit_face),
            stringResource(
                R.string.world_action_sheet_hit_face_uv_st,
                hit.faceIndex,
                LocaleFormatters.formatDecimal(hit.uv.x, decimals = 2),
                LocaleFormatters.formatDecimal(hit.uv.y, decimals = 2),
                LocaleFormatters.formatDecimal(hit.st.x, decimals = 2),
                LocaleFormatters.formatDecimal(hit.st.y, decimals = 2),
            ),
        )
        if (resolvedMedia != null) {
            val currentMediaUrl = SharedMediaLogic.activeUrlFor(resolvedMedia.entry, mediaImpl)
            DetailRow(stringResource(R.string.world_shared_media_detail_face), stringResource(R.string.world_shared_media_face_chip, resolvedMedia.faceIndex))
            DetailRow(stringResource(R.string.world_shared_media_url_label), currentMediaUrl.ifBlank { "—" })
            DetailRow(stringResource(R.string.world_shared_media_detail_home_url), resolvedMedia.entry.homeUrl.ifBlank { "—" })
            DetailRow(stringResource(R.string.world_shared_media_detail_state), stringResource(SharedMediaLogic.playbackStateLabelRes(mediaImpl?.state)))
        }
        DetailRow(
            stringResource(R.string.world_object_detail_geometry),
            stringResource(
                R.string.world_action_sheet_geometry_dimensions,
                kind,
                LocaleFormatters.formatDecimal(obj.scale.x, decimals = 2),
                LocaleFormatters.formatDecimal(obj.scale.y, decimals = 2),
                LocaleFormatters.formatDecimal(obj.scale.z, decimals = 2),
            ),
        )
        DetailRow(
            stringResource(R.string.world_object_detail_position),
            LocaleFormatters.format(
                "(%1\$s, %2\$s, %3\$s)",
                LocaleFormatters.formatDecimal(hit.worldPoint.x, decimals = 1),
                LocaleFormatters.formatDecimal(hit.worldPoint.y, decimals = 1),
                LocaleFormatters.formatDecimal(hit.worldPoint.z, decimals = 1),
            ),
        )
        DetailRow(stringResource(R.string.world_object_detail_traits), traits)
        val effectiveCostState = costState ?: obj.costData?.let { ResourceLoadState.Loaded(it) }
        if (effectiveCostState != null) {
            val loadedCost = (effectiveCostState as? ResourceLoadState.Loaded)?.data
            DetailRow(
                label = stringResource(R.string.world_object_weights_land_impact),
                value = loadedCost?.landImpact?.toString() ?: "—",
            )
            ThemedButton(
                onClick = { showWeightsBreakdown = !showWeightsBreakdown },
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("world_details_weights_toggle"),
            ) {
                Text(
                    stringResource(
                        if (showWeightsBreakdown) {
                            R.string.world_object_weights_less_info
                        } else {
                            R.string.world_object_weights_more_info
                        },
                    ),
                )
            }
            if (showWeightsBreakdown) {
                ObjectWeightsBreakdownCard(
                    state = effectiveCostState,
                    onRefresh = onRefreshCost,
                    cardTestTag = "world_details_weights_card",
                    refreshTestTag = "world_details_weights_refresh",
                )
            }
        }
        Text(
            text = stringResource(R.string.world_world_action_uuid, targetId?.toString() ?: "—"),
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
        )
    }
}

@Composable
private fun DetailRow(
    label: String,
    value: String,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = cs.onSurfaceVariant,
            modifier = Modifier.weight(0.34f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurface,
            modifier = Modifier.weight(0.66f),
        )
    }
}

/**
 * Accessible modal Object Details dialog shared with the nearby Objects screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ObjectDetailsDialog(
    host: ViewerHost,
    hit: PickHit,
    onDismiss: () -> Unit,
) {
    val session = host.session
    val scope = rememberCoroutineScope()
    val sessionState by session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val capabilities by session.capabilities.collectAsState()
    val hasObjectCostCap = !capabilities["GetObjectCost"].isNullOrBlank()
    val isSeated by session.isSeated.collectAsState()
    val propsMap by session.objectProperties.collectAsState()
    val knownNames by session.knownNames.collectAsState()
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by session.rlvaRestrictions.collectAsState()
    val quantizedAgentPos by rememberRlvaReachAgentPosition(session.agentPosition)
    val obj = hit.obj
    val targetId = hit.fullId ?: obj.fullId
    val touchReach =
        remember(rlvaEnabled, rlvaRestrictions, quantizedAgentPos, obj.localId, hit.worldPoint) {
            session.queryRlvaTouchReach(
                localId = obj.localId,
                position = hit.worldPoint,
                rlvaEnabled = rlvaEnabled,
            )
        }
    val maxTouchDist = touchReach.maxDistanceMeters
    val touchBlockedByRlva = touchReach.blockedByRlva
    val canUnsitByRlva =
        remember(rlvaEnabled, rlvaRestrictions) {
            !rlvaEnabled || session.rlva.canUnsit()
        }
    val sitReach =
        remember(rlvaEnabled, rlvaRestrictions, quantizedAgentPos, targetId) {
            session.queryRlvaSitReach(
                targetId = targetId,
                rlvaEnabled = rlvaEnabled,
            )
        }
    val maxSitDist = sitReach.maxDistanceMeters
    val sitTooFarByRlva = sitReach.blockedByDistance
    val sitBlockedByRlva = sitReach.blockedByRlva
    val unsitBlockedByRlva = !canUnsitByRlva
    val liveObj = targetId?.let { session.scene.findByFullId(it) } ?: obj
    val dialogMediaFace = SharedMediaLogic.resolveMediaFace(liveObj, hit.faceIndex)
    val dialogMediaImpl =
        if (targetId != null && dialogMediaFace != null) {
            session.mediaImplFor(targetId, dialogMediaFace.faceIndex)
        } else {
            null
        }
    val props = (targetId?.let { propsMap[it] }) ?: session.objectPropertiesFor(obj.localId, targetId)
    val ownerId = props?.ownerId ?: obj.ownerId
    val creatorId = props?.creatorId

    LaunchedEffect(obj.localId, targetId, isConnected) {
        if (!isConnected) return@LaunchedEffect
        val _ = runConnectedSessionAction(session) {
            session.requestObjectProperties(obj.localId, targetId)
        }
    }
    LaunchedEffect(ownerId, creatorId, isConnected) {
        if (!isConnected) return@LaunchedEffect
        if (ownerId != null) {
            val _ = runConnectedSessionAction(session) {
                session.requestAgentName(ownerId)
            }
        }
        if (creatorId != null) {
            val _ = runConnectedSessionAction(session) {
                session.requestAgentName(creatorId)
            }
        }
    }

    val dialogContext = LocalContext.current
    val displayName = resolveObjectDisplayName(
        obj,
        props,
        knownNames,
        fallbackLabel = stringResource(R.string.world_unnamed_object),
    )
    val ownerName = resolveObjectOwnerName(obj, props, knownNames)
    val creatorName =
        creatorId?.let { id ->
            if (id.mostSignificantBits == 0L && id.leastSignificantBits == 0L) {
                "—"
            } else {
                knownNames[id]?.takeIf { it.isNotBlank() } ?: "—"
            }
        } ?: "—"
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    var feedback by remember(hit) { mutableStateOf<String?>(null) }
    var showBuySheet by remember(hit) { mutableStateOf(false) }
    var dialogCostState by remember(obj.localId, targetId) {
        mutableStateOf<ResourceLoadState<ObjectCostData>>(
            liveObj.costData?.let { ResourceLoadState.Loaded(it) }
                ?: if (!isConnected || !hasObjectCostCap) {
                    ResourceLoadState.Unavailable
                } else {
                    ResourceLoadState.Idle
                },
        )
    }

    fun refreshDialogCost() {
        if (!isConnected || !hasObjectCostCap || targetId == null) {
            dialogCostState = liveObj.costData?.let { ResourceLoadState.Loaded(it) }
                ?: ResourceLoadState.Unavailable
            return
        }
        dialogCostState = ResourceLoadState.Loading
        scope.launch {
            dialogCostState = try {
                session.requestObjectCostResult(targetId).toResourceLoadState(dialogContext)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ResourceLoadState.Error(e.toUserFacingError(dialogContext))
            }
        }
    }

    LaunchedEffect(obj.localId, targetId, isConnected, hasObjectCostCap) {
        val cached = liveObj.costData
        if (cached != null) {
            dialogCostState = ResourceLoadState.Loaded(cached)
            return@LaunchedEffect
        }
        if (!isConnected || !hasObjectCostCap || targetId == null) {
            dialogCostState = ResourceLoadState.Unavailable
            return@LaunchedEffect
        }
        dialogCostState = ResourceLoadState.Loading
        dialogCostState = try {
            session.requestObjectCostResult(targetId).toResourceLoadState(dialogContext)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ResourceLoadState.Error(e.toUserFacingError(dialogContext))
        }
    }

    ThemedDialog(
        title = displayName,
        onDismissRequest = onDismiss,
        confirmButton = {
            ThemedButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                variant = ThemedButtonVariant.TEXT,
            ) { Text(stringResource(R.string.world_build_studio_close)) }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ObjectDetailsSummary(
                hit = hit,
                props = props,
                ownerName = ownerName,
                creatorName = creatorName,
                mediaFace = dialogMediaFace,
                mediaImpl = dialogMediaImpl,
                costState = dialogCostState,
                onRefreshCost = ::refreshDialogCost,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val detailsContext = LocalContext.current
                val rlvaLockedState = stringResource(R.string.world_rlva_locked_state)
                val dialogTouchNotice = rlvaTouchBlockedNotice(maxTouchDist)
                val dialogTouchBlockedMaxMsg = dialogTouchNotice.maxDistanceMeters?.let { limit ->
                    stringResource(dialogTouchNotice.resId, LocaleFormatters.formatMeters(limit))
                } ?: stringResource(dialogTouchNotice.resId)
                val dialogSitNotice = rlvaSitBlockedNotice(maxSitDist)
                val dialogSitBlockedMaxMsg = dialogSitNotice.maxDistanceMeters?.let { limit ->
                    stringResource(dialogSitNotice.resId, LocaleFormatters.formatMeters(limit))
                } ?: stringResource(dialogSitNotice.resId)
                ThemedButton(
                    enabled = !touchBlockedByRlva,
                    onClick = {
                        if (touchBlockedByRlva) {
                            feedback = dialogTouchBlockedMaxMsg
                        } else if (runConnectedSessionAction(session, disconnectedMsg, { feedback = it }) {
                                val _ = session.touchObject(obj.localId, hit.faceIndex, hit.worldPoint, hit.uv, hit.st, hit.normal, hit.binormal)
                            }
                        ) {
                            feedback = detailsContext.getString(R.string.world_action_status_touched_object, displayName)
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics {
                            if (touchBlockedByRlva) {
                                stateDescription = rlvaLockedState
                            }
                        }
                        .testTag("object_dialog_touch"),
                ) {
                    Text(
                        props?.touchName?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.world_area_search_action_touch),
                    )
                }

                if (isSeated) {
                    ThemedButton(
                        enabled = !unsitBlockedByRlva,
                        onClick = {
                            var ok = false
                            if (runConnectedSessionAction(session, disconnectedMsg, { feedback = it }) {
                                    ok = session.standUp()
                                }
                            ) {
                                feedback = dialogContext.getString(if (ok) R.string.world_action_standing_up else R.string.world_action_stand_blocked_rlva)
                            }
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics {
                                if (unsitBlockedByRlva) {
                                    stateDescription = rlvaLockedState
                                }
                            }
                            .testTag("object_dialog_stand"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) { Text(stringResource(R.string.world_world_action_stand)) }
                }
                if (targetId != null) {
                    ThemedButton(
                        enabled = !sitBlockedByRlva,
                        onClick = {
                            if (sitBlockedByRlva) {
                                feedback = if (sitTooFarByRlva) {
                                    dialogSitBlockedMaxMsg
                                } else {
                                    dialogContext.getString(R.string.world_action_sit_blocked_rlva)
                                }
                            } else {
                                var ok = false
                                if (runConnectedSessionAction(session, disconnectedMsg, { feedback = it }) {
                                        val sitOffset = WorldPicker.localSitOffset(hit, session.scene)
                                        ok = session.sitOn(targetId, sitOffset)
                                    }
                                ) {
                                    feedback = if (ok) dialogContext.getString(R.string.world_action_sitting_on, displayName) else dialogContext.getString(R.string.world_action_sit_blocked_rlva)
                                }
                            }
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics {
                                if (sitBlockedByRlva) {
                                    stateDescription = rlvaLockedState
                                }
                            }
                            .testTag("object_dialog_sit"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) { Text(props?.sitName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.world_world_sit)) }
                }

                if (props?.isForSale == true) {
                    ThemedButton(
                        onClick = { showBuySheet = true },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("object_dialog_buy"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) { Text(stringResource(R.string.world_action_buy_linden, props.salePrice)) }
                }

                if (targetId != null) {
                    ThemedButton(
                        onClick = {
                            host.openPaymentModal(
                                PaymentTarget.InWorldObject(
                                    id = targetId,
                                    name = displayName,
                                    localId = obj.localId,
                                    ownerId = ownerId?.takeIf { it != UUID(0, 0) } ?: obj.ownerId,
                                ),
                            )
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("object_dialog_pay"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) { Text(stringResource(R.string.social_people_pay_l)) }
                }

                ThemedButton(
                    onClick = {
                        host.setActiveBeacon(WorldBeacon(displayName, hit.worldPoint, obj.localId))
                        feedback = detailsContext.getString(R.string.world_action_status_beacon_set)
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("object_dialog_beacon"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) { Text(stringResource(R.string.world_world_action_beacon)) }
            }
            feedback?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.linkpointPoliteStatus(),
                )
            }
        }
    }

    if (showBuySheet && props != null && props.isForSale) {
        val buyHit = resolveLinksetRootHit(session.scene, hit, liveObj)
        val buyTargetId = buyHit.fullId ?: buyHit.obj.fullId
        val buyProps = (
            buyTargetId?.let { propsMap[it] }
                ?: session.objectPropertiesFor(buyHit.obj.localId, buyTargetId)
            )
            ?.takeIf { it.isForSale }
            ?: props
        val buyDisplayName = if (buyHit.obj.localId == hit.obj.localId) {
            displayName
        } else {
            resolveObjectDisplayName(buyHit.obj, buyProps, knownNames)
        }
        ObjectBuySheet(
            host = host,
            hit = buyHit,
            props = buyProps,
            displayName = buyDisplayName,
            onDismiss = { showBuySheet = false },
            onPurchased = { msg ->
                feedback = msg
                showBuySheet = false
            },
        )
    }
}

private fun formatPermMask(
    mask: Long,
    modifyLabel: String = "Modify",
    copyLabel: String = "Copy",
    transferLabel: String = "Transfer",
    noneLabel: String = "None",
): String {
    val parts =
        buildList {
            if ((mask and 0x00004000L) != 0L) add(modifyLabel)
            if ((mask and 0x00008000L) != 0L) add(copyLabel)
            if ((mask and 0x00002000L) != 0L) add(transferLabel)
        }
    return if (parts.isEmpty()) noneLabel else parts.joinToString(" · ")
}

@Composable
private fun WorldDetailsProfileButtons(
    host: ViewerHost,
    validOwnerId: UUID?,
    ownerName: String,
    validCreatorId: UUID?,
    creatorName: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (validOwnerId != null) {
            val ownerProfileFallback = stringResource(R.string.world_action_owner_fallback)
            ThemedButton(
                onClick = {
                    host.openProfile(
                        validOwnerId,
                        ownerName.takeUnless { it == "—" } ?: ownerProfileFallback,
                    )
                },
                modifier =
                Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("world_details_owner_profile"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Text(stringResource(R.string.world_world_action_owner_profile))
            }
        }
        if (validCreatorId != null && validCreatorId != validOwnerId) {
            val creatorProfileFallback = stringResource(R.string.world_action_creator_fallback)
            ThemedButton(
                onClick = {
                    host.openProfile(
                        validCreatorId,
                        creatorName.takeUnless { it == "—" } ?: creatorProfileFallback,
                    )
                },
                modifier =
                Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("world_details_creator_profile"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Text(stringResource(R.string.world_world_action_creator_profile))
            }
        }
    }
}
