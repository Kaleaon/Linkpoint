package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EventSeat
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.OndemandVideo
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.filled.VisibilityOff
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.scene.AssetBlacklistType
import app.linkpoint.core.scene.AvatarComplexityReport
import app.linkpoint.core.scene.AvatarRenderOverride
import app.linkpoint.core.scene.CameraFocusTarget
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
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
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
import java.util.UUID

internal fun worldActionUnpackStatusMessage(progress: UnpackProgressState): String? = when (progress) {
    is UnpackProgressState.Working -> progress.stepLabel
    is UnpackProgressState.Done -> progress.summary
    is UnpackProgressState.Unconfirmed -> progress.reason
    is UnpackProgressState.Error -> progress.reason
    UnpackProgressState.Idle -> null
}

/**
 * Resolve a display label for an in-world object using simulator ObjectProperties, known names,
 * hover text, or a deterministic `#localId` fallback.
 */
internal fun resolveObjectDisplayName(
    obj: SimObject,
    props: ObjectPropertiesInfo?,
    knownNames: Map<UUID, String>,
): String {
    val fullId = obj.fullId
    return props?.name?.takeIf { it.isNotBlank() }
        ?: fullId?.let { knownNames[it] }?.takeIf { it.isNotBlank() }
        ?: obj.text
            ?.lineSequence()
            ?.firstOrNull()
            ?.take(42)
            ?.takeIf { it.isNotBlank() }
        ?: "Object #${obj.localId}"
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

internal fun objectGeometryKindLabel(obj: SimObject): String = when {
    obj.sculpt?.kind == SculptKind.MESH -> "Mesh"
    obj.sculpt != null -> "Sculpt"
    obj.pcode == PCode.PRIM -> "Prim"
    else -> "Object (pcode ${obj.pcode})"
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
    onUnpackRezzedObject: (SimObject, String?) -> Unit = { target, name -> host.unpackRezzedObject(target, name) },
    onDismiss: () -> Unit,
) {
    val session = host.session
    val sessionState by session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    val isSeated by session.isSeated.collectAsState()
    val propsMap by session.objectProperties.collectAsState()
    val knownNames by session.knownNames.collectAsState()
    val mutedIds by session.mutedIds.collectAsState()
    val overrides by host.avatarOverrides.collectAsState()
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by session.rlvaRestrictions.collectAsState()
    val hideNames =
        remember(rlvaEnabled, rlvaRestrictions) {
            rlvaEnabled && !session.rlva.canShowNames()
        }
    val maxTouchDist =
        remember(rlvaEnabled, rlvaRestrictions) {
            if (rlvaEnabled) session.rlva.maxTouchDistanceMeters() else null
        }
    val touchBlockedByRlva = maxTouchDist != null && hit.distance > maxTouchDist
    val canSitByRlva =
        remember(rlvaEnabled, rlvaRestrictions) {
            !rlvaEnabled || session.rlva.canSit()
        }
    val maxSitDist =
        remember(rlvaEnabled, rlvaRestrictions) {
            if (rlvaEnabled) session.rlva.maxSitDistanceMeters() else null
        }
    val sitTooFarByRlva = maxSitDist != null && hit.distance > maxSitDist + 1e-3f
    val sitBlockedByRlva = !canSitByRlva || sitTooFarByRlva
    val cs = MaterialTheme.colorScheme

    val obj = hit.obj
    val targetId = hit.fullId ?: obj.fullId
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

    val displayName =
        if (hit.isAvatar) {
            if (hideNames) {
                "Resident"
            } else {
                targetId?.let { knownNames[it] }?.takeIf { it.isNotBlank() } ?: "Resident #${obj.localId}"
            }
        } else {
            resolveObjectDisplayName(obj, props, knownNames)
        }
    val ownerName = resolveObjectOwnerName(obj, props, knownNames)

    var showDetails by remember(hit) { mutableStateOf(false) }
    var showBuyConfirm by remember(hit) { mutableStateOf(false) }
    var showDeleteConfirm by remember(hit) { mutableStateOf(false) }
    var showPermanentDeleteDialog by remember(hit) { mutableStateOf(false) }
    var showReturnConfirmDialog by remember(hit) { mutableStateOf(false) }
    var pendingDerenderPermTarget by remember(hit) { mutableStateOf<Pair<UUID, AssetBlacklistType>?>(null) }
    var showEdit by remember(hit) { mutableStateOf(false) }
    var editName by remember(hit, props?.name) { mutableStateOf(props?.name?.ifBlank { displayName } ?: displayName) }
    var editDesc by remember(hit, props?.description) { mutableStateOf(props?.description.orEmpty()) }
    var showProfile by remember(hit) { mutableStateOf(false) }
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
                statusMsg = message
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
        buildString {
            if (hit.isAvatar) {
                append("Resident · %.1f m".format(hit.distance))
            } else {
                append("Owner: $ownerName · %.1f m · Face ${hit.faceIndex}".format(hit.distance))
                if (props?.isForSale == true) {
                    append(" · For Sale L$${props.salePrice} (${props.saleTypeLabel})")
                }
            }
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
                ThemedSectionTitle("Interact")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (targetId != null) {
                        ThemedHudChip(
                            label = "Profile",
                            icon = Icons.Filled.Person,
                            onClick = { showProfile = true },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_profile"),
                        )
                        ThemedHudChip(
                            label = "IM",
                            icon = Icons.AutoMirrored.Filled.Chat,
                            onClick = {
                                host.imTarget.value = targetId to displayName
                                onDismiss()
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_im"),
                        )
                        ThemedHudChip(
                            label = "Offer TP",
                            icon = Icons.Filled.TravelExplore,
                            onClick = {
                                if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                                        session.offerTeleport(targetId)
                                    }
                                ) {
                                    statusMsg = "Teleport offer sent"
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_offer_tp"),
                        )
                        ThemedHudChip(
                            label = "Add Friend",
                            icon = Icons.Filled.PersonAdd,
                            onClick = {
                                if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                                        session.sendFriendRequest(targetId)
                                    }
                                ) {
                                    statusMsg = "Friend request sent"
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_add_friend"),
                        )
                        if (targetId != session.selfId) {
                            ThemedHudChip(
                                label = "Pay L$",
                                icon = Icons.Filled.AttachMoney,
                                onClick = {
                                    host.openPaymentModal(PaymentTarget.Resident(targetId, displayName))
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_pay"),
                            )
                        }
                    }
                    ThemedHudChip(
                        label = "Focus",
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
                    ThemedHudChip(
                        label = "Beacon",
                        icon = Icons.Filled.Explore,
                        onClick = {
                            host.setActiveBeacon(WorldBeacon(displayName, hit.worldPoint, obj.localId))
                            statusMsg = "3D Beacon set"
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_beacon"),
                    )
                }

                if (targetId != null && targetId != session.selfId) {
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                    ThemedSectionTitle("Moderation")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val isMuted = targetId in mutedIds
                        ThemedHudChip(
                            label = if (isMuted) "Unblock" else "Block",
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
                                    statusMsg = if (isMuted) "Resident unblocked" else "Resident blocked"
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

                if (targetId != null) {
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                    val arcLabel =
                        avatarComplexity?.let {
                            "ARC ${it.score} · ${it.attachmentCount} attachments" +
                                if (it.isJellyDoll) " (JellyDoll)" else ""
                        } ?: "Avatar Rendering Override"
                    ThemedSectionTitle(arcLabel)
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
            } else {
                val touchLabel = props?.touchName?.takeIf { it.isNotBlank() } ?: "Touch"
                val sitLabel = props?.sitName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.world_world_sit)

                if (mediaFace != null) {
                    val activeMediaUrl = SharedMediaLogic.activeUrlFor(mediaFace.entry, mediaImpl)
                    val stateLabel = SharedMediaLogic.formatPlaybackState(mediaImpl?.state)
                    ThemedClickableSurface(
                        onClick = { onOpenSharedMedia(hit, mediaFace.faceIndex) },
                        color = cs.surfaceContainerHigh,
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.45f)),
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("world_action_media_url_badge"),
                    ) {
                        Row(
                            modifier =
                            Modifier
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
                                text =
                                stringResource(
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

                ThemedSectionTitle("Primary")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (mediaFace != null) {
                        ThemedHudChip(
                            label = stringResource(R.string.world_shared_media_chip_label),
                            icon = Icons.Filled.OndemandVideo,
                            active = true,
                            accent = cs.primary,
                            onClick = { onOpenSharedMedia(hit, mediaFace.faceIndex) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_media"),
                        )
                    }
                    ThemedHudChip(
                        label = touchLabel,
                        icon = Icons.Filled.TouchApp,
                        enabled = !touchBlockedByRlva,
                        stateDescription = if (touchBlockedByRlva) "Blocked by RLVa" else null,
                        onClick = {
                            if (touchBlockedByRlva) {
                                statusMsg = "Touch blocked by RLVa (max %.1f m)".format(maxTouchDist)
                            } else if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                                    session.touchObject(obj.localId, hit.faceIndex, hit.worldPoint, hit.uv, hit.st, hit.normal, hit.binormal)
                                }
                            ) {
                                statusMsg = "Touched face ${hit.faceIndex}"
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_touch"),
                    )
                    if (isSeated) {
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
                                    statusMsg = if (ok) "Standing up" else "Stand blocked by RLVa"
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_stand"),
                        )
                    }
                    if (targetId != null) {
                        ThemedHudChip(
                            label = sitLabel,
                            icon = Icons.Filled.EventSeat,
                            enabled = !sitBlockedByRlva,
                            stateDescription = if (sitBlockedByRlva) stringResource(R.string.world_rlva_locked_state) else null,
                            onClick = {
                                if (sitBlockedByRlva) {
                                    statusMsg = if (sitTooFarByRlva) {
                                        "Sit blocked by RLVa (max %.1f m)".format(maxSitDist)
                                    } else {
                                        "Sit blocked by RLVa"
                                    }
                                } else {
                                    var ok = false
                                    if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                                            val sitOffset = WorldPicker.localSitOffset(hit, session.scene)
                                            ok = session.sitOn(targetId, sitOffset)
                                        }
                                    ) {
                                        statusMsg = if (ok) "Sitting on $displayName" else "Sit blocked by RLVa"
                                    }
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_sit"),
                        )
                    }
                    if (props?.isForSale == true) {
                        ThemedHudChip(
                            label = "Buy L$${props.salePrice}",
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
                    ThemedHudChip(
                        label = "Details",
                        icon = Icons.Filled.Info,
                        checked = showDetails,
                        onClick = {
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
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_details"),
                    )
                    ThemedHudChip(
                        label = "Focus",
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
                    ThemedHudChip(
                        label = "Beacon",
                        icon = Icons.Filled.Explore,
                        onClick = {
                            host.setActiveBeacon(WorldBeacon(displayName, hit.worldPoint, obj.localId))
                            statusMsg = "3D Beacon set"
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_beacon"),
                    )
                    if (targetId != null) {
                        ThemedHudChip(
                            label = "Pay L$",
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
                            text = if (sitTooFarByRlva) {
                                stringResource(R.string.world_action_sit_blocked_rlva_max, maxSitDist)
                            } else {
                                stringResource(R.string.world_action_sit_blocked_rlva)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.tertiary,
                        )
                    }
                }

                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                ThemedSectionTitle("Build & Inventory")
                val selfAvatarLocalId = session.selfId?.let { session.scene.findByFullId(it)?.localId }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedHudChip(
                        label = "Edit",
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
                        label = "Build",
                        icon = Icons.Filled.Build,
                        onClick = { onOpenBuildStudio(hit, BuildStudioTab.OBJECT) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_build"),
                    )
                    ThemedHudChip(
                        label = "Contents",
                        icon = Icons.Filled.Code,
                        onClick = { onOpenBuildStudio(hit, BuildStudioTab.CONTENTS) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_contents"),
                    )
                    if (isLocalWornAttachment(attachRoot, selfAvatarLocalId)) {
                        ThemedHudChip(
                            label = "Detach",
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
                                        statusMsg = "Detach blocked by RLVa"
                                    }
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_detach"),
                        )
                    } else if (canAttachWorldObject(obj, attachRoot, ownerId, session.selfId)) {
                        ThemedHudChip(
                            label = "Attach",
                            icon = Icons.Filled.Checkroom,
                            onClick = {
                                var ok = false
                                if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                                        ok = session.attachWorldObject(worldActionRoot.localId, attachmentPt = 0, add = true)
                                    }
                                ) {
                                    statusMsg = if (ok) "Attached $displayName" else "Attach blocked by RLVa"
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_attach"),
                        )
                    }
                    if (showWorldInventoryActions) {
                        ThemedHudChip(
                            label = "Unpack",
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
                                        statusMsg = message
                                    }
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_unpack"),
                        )
                        ThemedHudChip(
                            label = "Take",
                            icon = Icons.Filled.Inventory2,
                            onClick = {
                                if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                                        session.takeObject(worldActionRoot.localId)
                                    }
                                ) {
                                    statusMsg = "Take request sent"
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_take"),
                        )
                        ThemedHudChip(
                            label = "Take Copy",
                            icon = Icons.Filled.ContentCopy,
                            onClick = {
                                if (runConnectedSessionAction(session, disconnectedMsg, { statusMsg = it }) {
                                        session.takeCopyObject(worldActionRoot.localId)
                                    }
                                ) {
                                    statusMsg = "Take Copy request sent"
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_take_copy"),
                        )
                    }
                }

                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                ThemedSectionTitle("Danger & Moderation")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (showWorldInventoryActions) {
                        ThemedHudChip(
                            label = "Return",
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
                            label = "Delete",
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
                            label = if (isMuted) "Unblock" else "Block",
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
                                    statusMsg = if (isMuted) "Object unblocked" else "Object blocked"
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("world_action_mute"),
                        )
                        val derenderRoot =
                            attachRoot ?: session.scene.root(obj)?.takeUnless { it.isAvatar } ?: obj
                        val derenderTargetId = derenderRoot.fullId ?: targetId
                        if (derenderTargetId != session.selfId) {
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

            // Dedicated purchase preview modal
            if (showBuyConfirm && props != null && props.isForSale && !hit.isAvatar) {
                ObjectBuySheet(
                    host = host,
                    hit = hit,
                    props = props,
                    displayName = displayName,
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
                    color = cs.errorContainer.copy(alpha = 0.6f),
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
                                        statusMsg = "Move to Trash request sent"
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

            // Inline Object Details inspection section
            if (showDetails && !hit.isAvatar) {
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                ThemedSectionTitle("Object Details")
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
                    onEditPermissions = { onOpenBuildStudio(hit, BuildStudioTab.PERMISSIONS) },
                )
                val validOwnerId = ownerId?.takeUnless { it.mostSignificantBits == 0L && it.leastSignificantBits == 0L }
                val validCreatorId =
                    creatorId?.takeUnless {
                        it.mostSignificantBits == 0L &&
                            it.leastSignificantBits == 0L
                    }
                if (validOwnerId != null || validCreatorId != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (validOwnerId != null) {
                            ThemedButton(
                                onClick = {
                                    host.openProfile(
                                        validOwnerId,
                                        ownerName.takeUnless { it == "—" } ?: "Owner",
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
                            ThemedButton(
                                onClick = {
                                    host.openProfile(
                                        validCreatorId,
                                        creatorName.takeUnless { it == "—" } ?: "Creator",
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
            }

            // Inline Object Name & Description edit section
            if (showEdit && !hit.isAvatar) {
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                ThemedSectionTitle("Object Name & Description")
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
                                statusMsg = "Updated name & description"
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
                    it == (unpackProgress as? UnpackProgressState.Error)?.reason ||
                        it == (unpackProgress as? UnpackProgressState.Unconfirmed)?.reason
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
                    statusMsg = "Return request sent"
                }
            },
            onDismiss = { showReturnConfirmDialog = false },
            confirmTestTag = "world_action_return_confirm",
        )
    }

    pendingDerenderPermTarget?.let { (derenderId, blacklistType) ->
        ConfirmDestructiveDialog(
            title = stringResource(R.string.world_confirm_derender_perm_title),
            message = stringResource(R.string.world_confirm_derender_perm_message, displayName),
            confirmLabel = stringResource(R.string.world_confirm_derender_perm_action),
            onConfirm = {
                pendingDerenderPermTarget = null
                if (host.derenderPermanent(derenderId, displayName, blacklistType)) {
                    onDismiss()
                }
            },
            onDismiss = { pendingDerenderPermTarget = null },
            confirmTestTag = "world_action_derender_perm_confirm",
        )
    }

    if (showProfile && targetId != null) {
        ProfileDialog(host = host, id = targetId, name = displayName, onDismiss = { showProfile = false })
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
    onEditPermissions: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val obj = hit.obj
    val targetId = hit.fullId ?: obj.fullId
    val resolvedMedia = mediaFace ?: SharedMediaLogic.resolveMediaFace(obj, hit.faceIndex)
    val description = props?.description?.takeIf { it.isNotBlank() } ?: "—"
    val kind = objectGeometryKindLabel(obj)
    val traits =
        buildList {
            if (obj.parentId != 0L) add("Child of #${obj.parentId}") else add("Root")
            if (obj.particles != null) add("Particles")
            if (obj.light != null) add("Light")
            if (obj.isAnimesh) add("Animesh")
            if (resolvedMedia != null) add("Shared Media")
            if (props?.isForSale == true) add("For Sale L$${props.salePrice} (${props.saleTypeLabel})")
        }.joinToString(" · ")

    Column(
        modifier = Modifier.fillMaxWidth().testTag("world_object_details_section"),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        DetailRow("Description", description)
        DetailRow("Owner", ownerName)
        DetailRow("Creator", creatorName)
        if (props != null) {
            DetailRow("Your Perms", formatPermMask(props.ownerMask))
            DetailRow("Next Owner", formatPermMask(props.nextOwnerMask))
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
                "Sale",
                if (props.isForSale) "${props.saleTypeLabel} — L$${props.salePrice}" else "Not for sale",
            )
        }
        DetailRow("Distance", "%.2f m".format(hit.distance))
        DetailRow(
            "Hit Face",
            "Face ${hit.faceIndex} · UV (%.2f, %.2f) · ST (%.2f, %.2f)".format(
                hit.uv.x,
                hit.uv.y,
                hit.st.x,
                hit.st.y,
            ),
        )
        if (resolvedMedia != null) {
            val currentMediaUrl = SharedMediaLogic.activeUrlFor(resolvedMedia.entry, mediaImpl)
            DetailRow("Media Face", "Face ${resolvedMedia.faceIndex}")
            DetailRow("Media URL", currentMediaUrl.ifBlank { "—" })
            DetailRow("Home URL", resolvedMedia.entry.homeUrl.ifBlank { "—" })
            DetailRow("Media State", SharedMediaLogic.formatPlaybackState(mediaImpl?.state))
        }
        DetailRow("Geometry", "$kind · %.2f × %.2f × %.2f m".format(obj.scale.x, obj.scale.y, obj.scale.z))
        DetailRow("Position", "(%.1f, %.1f, %.1f)".format(hit.worldPoint.x, hit.worldPoint.y, hit.worldPoint.z))
        DetailRow("Traits", traits)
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
    val isSeated by session.isSeated.collectAsState()
    val propsMap by session.objectProperties.collectAsState()
    val knownNames by session.knownNames.collectAsState()
    val obj = hit.obj
    val targetId = hit.fullId ?: obj.fullId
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

    LaunchedEffect(obj.localId, targetId) {
        session.requestObjectProperties(obj.localId, targetId)
    }
    LaunchedEffect(ownerId, creatorId) {
        if (ownerId != null) session.requestAgentName(ownerId)
        if (creatorId != null) session.requestAgentName(creatorId)
    }

    val displayName = resolveObjectDisplayName(obj, props, knownNames)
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
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    onClick = {
                        if (runConnectedSessionAction(session, disconnectedMsg, { feedback = it }) {
                                val _ = session.touchObject(obj.localId, hit.faceIndex, hit.worldPoint, hit.uv, hit.st, hit.normal, hit.binormal)
                            }
                        ) {
                            feedback = "Touched $displayName"
                        }
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("object_dialog_touch"),
                ) { Text(props?.touchName?.takeIf { it.isNotBlank() } ?: "Touch") }

                if (isSeated) {
                    ThemedButton(
                        onClick = {
                            val ok = session.standUp()
                            feedback = if (ok) "Standing up" else "Stand blocked by RLVa"
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("object_dialog_stand"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) { Text(stringResource(R.string.world_world_action_stand)) }
                }
                if (targetId != null) {
                    ThemedButton(
                        onClick = {
                            val sitOffset = WorldPicker.localSitOffset(hit, session.scene)
                            val ok = session.sitOn(targetId, sitOffset)
                            feedback = if (ok) "Sitting on $displayName" else "Sit blocked by RLVa"
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("object_dialog_sit"),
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
                        feedback = "3D Beacon set"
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
        ObjectBuySheet(
            host = host,
            hit = hit,
            props = props,
            displayName = displayName,
            onDismiss = { showBuySheet = false },
            onPurchased = { msg ->
                feedback = msg
                showBuySheet = false
            },
        )
    }
}

private fun formatPermMask(mask: Long): String {
    val parts =
        buildList {
            if ((mask and 0x00004000L) != 0L) add("Modify")
            if ((mask and 0x00008000L) != 0L) add("Copy")
            if ((mask and 0x00002000L) != 0L) add("Transfer")
        }
    return if (parts.isEmpty()) "None" else parts.joinToString(" · ")
}
