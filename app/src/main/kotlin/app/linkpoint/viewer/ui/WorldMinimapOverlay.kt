package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Landscape
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.AutoPilotState
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.ParcelOverlayGrid
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.scene.AltitudeRelation
import app.linkpoint.core.scene.MiniMapAvatarPip
import app.linkpoint.core.scene.MiniMapChatRanges
import app.linkpoint.core.scene.MiniMapNavigation
import app.linkpoint.core.scene.MiniMapObjectDot
import app.linkpoint.core.scene.MiniMapRelationshipKind
import app.linkpoint.core.scene.MiniMapState
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WaypointTarget
import app.linkpoint.core.tools.MapTiles
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.AutoPilotAnnouncementHelper
import app.linkpoint.viewer.ui.components.AutoPilotAnnouncementTracker
import app.linkpoint.viewer.ui.components.NonModalPanelFocusEffect
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedHudSurface
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.TransitionPoliteAnnouncer
import app.linkpoint.viewer.ui.components.linkpointFocusable
import app.linkpoint.viewer.ui.components.linkpointFocusableHeader
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

internal object MinimapAccessibility {
    const val REGION_CENTER_COORD = 128f
    const val MASKED_RESIDENT_NAME = "A resident"

    fun displayNameForPip(pip: MiniMapAvatarPip, rlvaCanShowNames: Boolean): String = if (!rlvaCanShowNames) {
        MASKED_RESIDENT_NAME
    } else {
        pip.name.takeIf { it.isNotBlank() } ?: "Resident"
    }

    fun relationshipLabel(relationship: MiniMapRelationshipKind): String = when (relationship) {
        MiniMapRelationshipKind.FRIEND -> "Friend"
        MiniMapRelationshipKind.BLOCKED -> "Blocked"
        MiniMapRelationshipKind.RESIDENT -> "Resident"
    }

    fun altitudeArrow(altitude: AltitudeRelation): String = when (altitude) {
        AltitudeRelation.ABOVE -> "▲"
        AltitudeRelation.LEVEL -> "●"
        AltitudeRelation.BELOW -> "▼"
    }

    fun formatCalloutMetadata(
        distanceMeters: Int,
        altitude: AltitudeRelation,
        altitudeStatusText: String,
        relationshipLabel: String,
        rlvaCanShowLocation: Boolean,
    ): String = if (rlvaCanShowLocation) {
        "${distanceMeters}m · $altitudeStatusText · $relationshipLabel"
    } else {
        "${altitudeArrow(altitude)} · $relationshipLabel"
    }

    fun formatContentDescription(
        selfPos: Vec3,
        rlvaCanShowLocation: Boolean,
        pipCount: Int,
        zoomLabel: String,
        friendCount: Int = 0,
        blockedCount: Int = 0,
    ): String {
        val avatarLabel = when (pipCount) {
            0 -> "0 nearby avatars"
            1 -> "1 nearby avatar"
            else -> "$pipCount nearby avatars"
        }
        val roleBreakdown = buildList {
            if (friendCount > 0) {
                add(if (friendCount == 1) "1 friend" else "$friendCount friends")
            }
            if (blockedCount > 0) {
                add("$blockedCount blocked")
            }
        }.joinToString(", ")
        val roleSuffix = if (roleBreakdown.isNotEmpty()) ", $roleBreakdown" else ""
        return if (rlvaCanShowLocation) {
            "Mini-Map at ${selfPos.x.roundToInt()}, ${selfPos.y.roundToInt()}, zoom $zoomLabel, $avatarLabel$roleSuffix"
        } else {
            "Mini-Map, zoom $zoomLabel, $avatarLabel$roleSuffix"
        }
    }

    fun formatStateDescription(
        rotateWithCamera: Boolean,
        activeWaypoint: WaypointTarget?,
        rlvaCanShowLocation: Boolean,
    ): String {
        val orientation = if (rotateWithCamera) "Camera-up" else "North-up"
        val waypointText = activeWaypoint?.let { wp ->
            if (rlvaCanShowLocation) {
                val target = wp.label?.takeIf { it.isNotBlank() } ?: "${wp.x.roundToInt()}, ${wp.y.roundToInt()}"
                ", waypoint $target"
            } else {
                ", waypoint active"
            }
        } ?: ""
        return "$orientation$waypointText"
    }

    fun findNearestPip(pips: List<MiniMapAvatarPip>, selfPos: Vec3): MiniMapAvatarPip? = pips.minByOrNull { pip ->
        hypot((pip.x - selfPos.x).toDouble(), (pip.y - selfPos.y).toDouble())
    }

    fun buildMinimapCanvasSemantics(
        description: String,
        state: String,
        nearestPip: MiniMapAvatarPip?,
        onWalkToCenter: () -> Unit,
        onTeleportToCenter: () -> Unit,
        onWalkToNearest: ((MiniMapAvatarPip) -> Unit)? = null,
        onTeleportToNearest: ((MiniMapAvatarPip) -> Unit)? = null,
        rlvaCanShowNames: Boolean = true,
        onSelectNearest: ((MiniMapAvatarPip) -> Unit)? = null,
    ): SemanticsPropertyReceiver.() -> Unit = {
        contentDescription = description
        stateDescription = state
        customActions = buildList {
            add(
                CustomAccessibilityAction("Walk to region center") {
                    onWalkToCenter()
                    true
                },
            )
            add(
                CustomAccessibilityAction("Teleport to region center") {
                    onTeleportToCenter()
                    true
                },
            )
            if (nearestPip != null) {
                val targetName = if (!rlvaCanShowNames) {
                    MASKED_RESIDENT_NAME
                } else {
                    nearestPip.name.takeIf { it.isNotBlank() } ?: "nearest avatar"
                }
                if (onSelectNearest != null) {
                    add(
                        CustomAccessibilityAction("Inspect $targetName") {
                            onSelectNearest(nearestPip)
                            true
                        },
                    )
                }
                if (onWalkToNearest != null) {
                    add(
                        CustomAccessibilityAction("Walk to $targetName") {
                            onWalkToNearest(nearestPip)
                            true
                        },
                    )
                }
                if (onTeleportToNearest != null) {
                    add(
                        CustomAccessibilityAction("Teleport to $targetName") {
                            onTeleportToNearest(nearestPip)
                            true
                        },
                    )
                }
            }
        }
    }

    fun handleMinimapKeyEvent(
        key: Key,
        type: KeyEventType,
        isShiftPressed: Boolean,
        onWalk: () -> Unit,
        onTeleport: () -> Unit,
    ): Boolean {
        if (type != KeyEventType.KeyDown) return false
        return when (key) {
            Key.Enter, Key.Spacebar, Key.DirectionCenter -> {
                if (isShiftPressed) onTeleport() else onWalk()
                true
            }

            else -> false
        }
    }
}

/**
 * Floating 3D Mini-Map HUD overlay modeled on Firestorm & Lumiya:
 * - Translucent radar canvas with aligned region map tile or procedural terrain backdrop, camera FOV cone, and rotating/North-up modes
 * - Relationship- and altitude-coded avatar pips (friend diamond, blocked crossed square, resident `▲`/`●`/`▼`)
 * - Tap an avatar pip to inspect with Walk/TP callout pill; tap empty terrain to walk via autopilot; long-press to local teleport
 * - Respects RLVa `@showminimap=n`, `@showloc=n`, and `@shownames=n`
 */
@Composable
fun WorldMinimapOverlay(
    state: MiniMapState,
    selfPos: Vec3,
    selfId: UUID?,
    cameraYawRad: Float,
    nearbyAvatars: List<NearbyAvatar>,
    rlvaCanShowMinimap: Boolean,
    rlvaCanShowLocation: Boolean,
    onTapWalk: (x: Float, y: Float) -> Unit,
    onLongPressTeleport: (x: Float, y: Float) -> Unit,
    onCycleZoom: () -> Unit,
    onToggleRotate: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    canvasSizeOverride: Dp? = null,
    collapsedToPill: Boolean = false,
    restoreFocusRequester: FocusRequester? = null,
    rlvaCanShowNames: Boolean = true,
    region: RegionInfo? = null,
    mapServerUrl: String? = null,
    terrainTileBitmapFlow: StateFlow<ImageBitmap?>? = null,
    friendIds: Set<UUID> = emptySet(),
    mutedIds: Set<UUID> = emptySet(),
    onTeleportToAvatar: ((MiniMapAvatarPip) -> Unit)? = null,
    onFocusAvatar: (MiniMapAvatarPip) -> Unit = {},
    onOpenProfile: (MiniMapAvatarPip) -> Unit = {},
    onStartIm: (MiniMapAvatarPip) -> Unit = {},
    chatRanges: MiniMapChatRanges = MiniMapChatRanges(),
    parcelOverlay: ParcelOverlayGrid = ParcelOverlayGrid.EMPTY,
    sceneObjects: List<MiniMapObjectDot> = emptyList(),
    onPan: (panOffsetX: Float, panOffsetY: Float) -> Unit = { _, _ -> },
    onRecenter: () -> Unit = {},
    onToggleAutoCenter: (Boolean) -> Unit = {},
    onToggleChatRings: (Boolean) -> Unit = {},
    onToggleWhisperRing: (Boolean) -> Unit = {},
    onToggleChatRing: (Boolean) -> Unit = {},
    onToggleShoutRing: (Boolean) -> Unit = {},
    onToggleShowObjects: (Boolean) -> Unit = {},
    onToggleShowPropertyLines: (Boolean) -> Unit = {},
    onToggleShowParcelsForSale: (Boolean) -> Unit = {},
    onStartTracking: (MiniMapAvatarPip) -> Unit = {},
    onStopTracking: () -> Unit = {},
    onOpenAboutLand: () -> Unit = {},
    onOpenWorldMap: () -> Unit = {},
) {
    if (!state.visible || !rlvaCanShowMinimap) return
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val look = LocalLinkpointLook.current
    val headerFocusRequester = remember { FocusRequester() }
    NonModalPanelFocusEffect(
        panelFocusRequester = headerFocusRequester,
        restoreFocusRequester = restoreFocusRequester,
        focusKey = state.visible,
    )
    val (viewCenterX, viewCenterY) = MiniMapNavigation.viewportCenter(
        selfPos = selfPos,
        panOffsetX = state.panOffsetX,
        panOffsetY = state.panOffsetY,
    )
    val currentSelfPos by rememberUpdatedState(selfPos)
    val currentViewCenterX by rememberUpdatedState(viewCenterX)
    val currentViewCenterY by rememberUpdatedState(viewCenterY)
    val currentPanOffsetX by rememberUpdatedState(state.panOffsetX)
    val currentPanOffsetY by rememberUpdatedState(state.panOffsetY)
    val currentCameraYawRad by rememberUpdatedState(cameraYawRad)
    val currentZoom by rememberUpdatedState(state.zoom)
    val currentRotateWithCamera by rememberUpdatedState(state.rotateWithCamera)
    val currentOnTapWalk by rememberUpdatedState(onTapWalk)
    val currentOnLongPressTeleport by rememberUpdatedState(onLongPressTeleport)
    val currentOnPan by rememberUpdatedState(onPan)
    var menuExpanded by remember { mutableStateOf(false) }
    val parcelGeometry = remember(parcelOverlay.revision) {
        MiniMapNavigation.buildParcelGeometry(parcelOverlay)
    }
    val pips = remember(nearbyAvatars, selfId, selfPos.z, friendIds, mutedIds) {
        MiniMapNavigation.buildAvatarPips(
            nearby = nearbyAvatars,
            selfId = selfId,
            selfZ = selfPos.z,
            friendIds = friendIds,
            mutedIds = mutedIds,
        )
    }
    val currentPips by rememberUpdatedState(pips)
    val hitRadiusPx = with(LocalDensity.current) { 24.dp.toPx() }
    val currentHitRadiusPx by rememberUpdatedState(hitRadiusPx)
    var selectedPipId by remember { mutableStateOf<UUID?>(null) }
    val selectedPip = remember(pips, selectedPipId) {
        selectedPipId?.let { id -> pips.firstOrNull { it.id == id } }
    }
    val friendCount = remember(pips) { pips.count { it.relationship == MiniMapRelationshipKind.FRIEND } }
    val blockedCount = remember(pips) { pips.count { it.relationship == MiniMapRelationshipKind.BLOCKED } }

    val backdropUrl = remember(region?.handle, region?.gridX, region?.gridY, mapServerUrl) {
        if (region != null && region.handle != 0L) {
            MapTiles.tileUrl(region.gridX, region.gridY, mapServerUrl)
        } else {
            null
        }
    }

    val widthModifier = if (compact) Modifier.width(168.dp) else Modifier.width(196.dp)
    val radarCanvasSize = canvasSizeOverride ?: if (compact) HUD_MINIMAP_COMPACT_CANVAS else HUD_MINIMAP_STANDARD_CANVAS

    if (collapsedToPill) {
        ThemedHudSurface(
            modifier = modifier
                .then(widthModifier)
                .defaultMinSize(minHeight = 48.dp)
                .semantics { paneTitle = "Mini-Map" }
                .testTag("world_minimap_overlay"),
            accentColor = cs.primary,
            showTopStrip = true,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (rlvaCanShowLocation) {
                        "${selfPos.x.roundToInt()}, ${selfPos.y.roundToInt()}"
                    } else {
                        "Mini-Map"
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .linkpointFocusableHeader(headerFocusRequester),
                )
                ThemedIconButton(
                    onClick = onClose,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("minimap_close_button"),
                ) {
                    Icon(Icons.Filled.Close, contentDescription = "Close Mini-Map", modifier = Modifier.size(18.dp))
                }
            }
        }
        return
    }

    val terrainBitmap: ImageBitmap? = if (backdropUrl == null && terrainTileBitmapFlow != null) {
        terrainTileBitmapFlow.collectAsState().value
    } else {
        null
    }

    ThemedHudSurface(
        modifier = modifier
            .then(widthModifier)
            .semantics { paneTitle = "Mini-Map" }
            .testTag("world_minimap_overlay"),
        accentColor = cs.primary,
        showTopStrip = true,
    ) {
        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (rlvaCanShowLocation) {
                        "${selfPos.x.roundToInt()}, ${selfPos.y.roundToInt()}"
                    } else {
                        "Mini-Map"
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .linkpointFocusableHeader(headerFocusRequester),
                )
                Box {
                    ThemedIconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("minimap_menu_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = stringResource(R.string.world_minimap_menu_cd),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        modifier = Modifier.testTag("minimap_overflow_menu"),
                    ) {
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.world_minimap_chat_rings)) },
                            leadingIcon = {
                                if (state.showChatRings) {
                                    Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                            },
                            onClick = { onToggleChatRings(!state.showChatRings) },
                            modifier = Modifier.testTag("minimap_menu_chat_rings"),
                        )
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.world_minimap_ring_whisper)) },
                            enabled = state.showChatRings,
                            leadingIcon = {
                                if (state.showWhisperRing) {
                                    Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                            },
                            onClick = { onToggleWhisperRing(!state.showWhisperRing) },
                            modifier = Modifier.testTag("minimap_menu_whisper_ring"),
                        )
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.world_minimap_ring_chat)) },
                            enabled = state.showChatRings,
                            leadingIcon = {
                                if (state.showChatRing) {
                                    Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                            },
                            onClick = { onToggleChatRing(!state.showChatRing) },
                            modifier = Modifier.testTag("minimap_menu_chat_ring"),
                        )
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.world_minimap_ring_shout)) },
                            enabled = state.showChatRings,
                            leadingIcon = {
                                if (state.showShoutRing) {
                                    Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                            },
                            onClick = { onToggleShoutRing(!state.showShoutRing) },
                            modifier = Modifier.testTag("minimap_menu_shout_ring"),
                        )
                        HorizontalDivider()
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.world_minimap_auto_center)) },
                            leadingIcon = {
                                if (state.autoCenter) {
                                    Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                            },
                            onClick = { onToggleAutoCenter(!state.autoCenter) },
                            modifier = Modifier.testTag("minimap_menu_auto_center"),
                        )
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.world_minimap_recenter)) },
                            leadingIcon = {
                                Icon(Icons.Filled.MyLocation, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                menuExpanded = false
                                onRecenter()
                            },
                            modifier = Modifier.testTag("minimap_menu_recenter"),
                        )
                        if (state.trackedAvatarId != null) {
                            ThemedDropdownMenuItem(
                                text = { Text(stringResource(R.string.world_minimap_stop_tracking)) },
                                leadingIcon = {
                                    Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                },
                                onClick = {
                                    menuExpanded = false
                                    onStopTracking()
                                },
                                modifier = Modifier.testTag("minimap_menu_stop_tracking"),
                            )
                        }
                        HorizontalDivider()
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.world_minimap_show_objects)) },
                            leadingIcon = {
                                if (state.showObjects) {
                                    Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                            },
                            onClick = { onToggleShowObjects(!state.showObjects) },
                            modifier = Modifier.testTag("minimap_menu_show_objects"),
                        )
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.world_minimap_show_property_lines)) },
                            leadingIcon = {
                                if (state.showPropertyLines) {
                                    Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                            },
                            onClick = { onToggleShowPropertyLines(!state.showPropertyLines) },
                            modifier = Modifier.testTag("minimap_menu_show_property_lines"),
                        )
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.world_minimap_show_parcels_for_sale)) },
                            leadingIcon = {
                                if (state.showParcelsForSale) {
                                    Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                            },
                            onClick = { onToggleShowParcelsForSale(!state.showParcelsForSale) },
                            modifier = Modifier.testTag("minimap_menu_show_parcels_for_sale"),
                        )
                        HorizontalDivider()
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.world_minimap_about_land)) },
                            leadingIcon = {
                                Icon(Icons.Filled.Landscape, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                menuExpanded = false
                                onOpenAboutLand()
                            },
                            modifier = Modifier.testTag("minimap_menu_about_land"),
                        )
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.world_minimap_world_map)) },
                            leadingIcon = {
                                Icon(Icons.Filled.Map, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                menuExpanded = false
                                onOpenWorldMap()
                            },
                            modifier = Modifier.testTag("minimap_menu_world_map"),
                        )
                    }
                }
                ThemedIconButton(
                    onClick = onClose,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("minimap_close_button"),
                ) {
                    Icon(Icons.Filled.Close, contentDescription = "Close Mini-Map", modifier = Modifier.size(18.dp))
                }
            }

            val nearestPip = remember(pips, selfPos) {
                MinimapAccessibility.findNearestPip(pips, selfPos)
            }
            val minimapDescription = remember(selfPos, rlvaCanShowLocation, pips.size, state.zoom.label, friendCount, blockedCount) {
                MinimapAccessibility.formatContentDescription(
                    selfPos = selfPos,
                    rlvaCanShowLocation = rlvaCanShowLocation,
                    pipCount = pips.size,
                    zoomLabel = state.zoom.label,
                    friendCount = friendCount,
                    blockedCount = blockedCount,
                )
            }
            val minimapState = remember(state.rotateWithCamera, state.activeWaypoint, rlvaCanShowLocation) {
                MinimapAccessibility.formatStateDescription(
                    rotateWithCamera = state.rotateWithCamera,
                    activeWaypoint = state.activeWaypoint,
                    rlvaCanShowLocation = rlvaCanShowLocation,
                )
            }

            Box(
                modifier = Modifier
                    .size(radarCanvasSize)
                    .align(Alignment.CenterHorizontally)
                    .clip(look.tileShape)
                    .background(Color(MapTiles.WATER_COLOR))
                    .linkpointFocusable(shape = look.tileShape)
                    .onKeyEvent { event ->
                        MinimapAccessibility.handleMinimapKeyEvent(
                            key = event.key,
                            type = event.type,
                            isShiftPressed = event.isShiftPressed,
                            onWalk = {
                                val target = nearestPip
                                if (target != null) {
                                    onTapWalk(target.x, target.y)
                                } else {
                                    onTapWalk(
                                        MinimapAccessibility.REGION_CENTER_COORD,
                                        MinimapAccessibility.REGION_CENTER_COORD,
                                    )
                                }
                            },
                            onTeleport = {
                                val target = nearestPip
                                if (target != null) {
                                    if (onTeleportToAvatar != null) {
                                        onTeleportToAvatar(target)
                                    } else {
                                        onLongPressTeleport(target.x, target.y)
                                    }
                                } else {
                                    onLongPressTeleport(
                                        MinimapAccessibility.REGION_CENTER_COORD,
                                        MinimapAccessibility.REGION_CENTER_COORD,
                                    )
                                }
                            },
                        )
                    }
                    .semantics(
                        properties = MinimapAccessibility.buildMinimapCanvasSemantics(
                            description = minimapDescription,
                            state = minimapState,
                            nearestPip = nearestPip,
                            onWalkToCenter = {
                                onTapWalk(
                                    MinimapAccessibility.REGION_CENTER_COORD,
                                    MinimapAccessibility.REGION_CENTER_COORD,
                                )
                            },
                            onTeleportToCenter = {
                                onLongPressTeleport(
                                    MinimapAccessibility.REGION_CENTER_COORD,
                                    MinimapAccessibility.REGION_CENTER_COORD,
                                )
                            },
                            onWalkToNearest = { pip -> onTapWalk(pip.x, pip.y) },
                            onTeleportToNearest = { pip ->
                                if (onTeleportToAvatar != null) {
                                    onTeleportToAvatar(pip)
                                } else {
                                    onLongPressTeleport(pip.x, pip.y)
                                }
                            },
                            rlvaCanShowNames = rlvaCanShowNames,
                            onSelectNearest = { pip -> selectedPipId = pip.id },
                        ),
                    )
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = { offset ->
                                val hit = MiniMapNavigation.hitTestPip(
                                    pips = currentPips,
                                    tapX = offset.x,
                                    tapY = offset.y,
                                    canvasWidth = size.width.toFloat(),
                                    canvasHeight = size.height.toFloat(),
                                    centerX = currentViewCenterX,
                                    centerY = currentViewCenterY,
                                    zoom = currentZoom,
                                    rotateWithCamera = currentRotateWithCamera,
                                    cameraYawRad = currentCameraYawRad,
                                    hitRadiusPx = currentHitRadiusPx,
                                )
                                if (hit != null) {
                                    selectedPipId = hit.id
                                } else {
                                    selectedPipId = null
                                    val u = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                    val v = (offset.y / size.height.toFloat()).coerceIn(0f, 1f)
                                    val (rx, ry) = MiniMapNavigation.normalizedTapToRegionCoord(
                                        u = u,
                                        v = v,
                                        centerX = currentViewCenterX,
                                        centerY = currentViewCenterY,
                                        zoom = currentZoom,
                                        rotateWithCamera = currentRotateWithCamera,
                                        cameraYawRad = currentCameraYawRad,
                                    )
                                    currentOnTapWalk(rx, ry)
                                }
                            },
                            onLongPress = { offset ->
                                selectedPipId = null
                                val u = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                val v = (offset.y / size.height.toFloat()).coerceIn(0f, 1f)
                                val (rx, ry) = MiniMapNavigation.normalizedTapToRegionCoord(
                                    u = u,
                                    v = v,
                                    centerX = currentViewCenterX,
                                    centerY = currentViewCenterY,
                                    zoom = currentZoom,
                                    rotateWithCamera = currentRotateWithCamera,
                                    cameraYawRad = currentCameraYawRad,
                                )
                                currentOnLongPressTeleport(rx, ry)
                            },
                        )
                    }
                    .pointerInput(Unit) {
                        var dragPanX = 0f
                        var dragPanY = 0f
                        detectDragGestures(
                            onDragStart = {
                                dragPanX = currentPanOffsetX
                                dragPanY = currentPanOffsetY
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                val (nextX, nextY) = MiniMapNavigation.applyDragPan(
                                    selfPos = currentSelfPos,
                                    currentPanOffsetX = dragPanX,
                                    currentPanOffsetY = dragPanY,
                                    dragDeltaPxX = dragAmount.x,
                                    dragDeltaPxY = dragAmount.y,
                                    canvasWidthPx = size.width.toFloat(),
                                    canvasHeightPx = size.height.toFloat(),
                                    zoom = currentZoom,
                                    rotateWithCamera = currentRotateWithCamera,
                                    cameraYawRad = currentCameraYawRad,
                                )
                                dragPanX = nextX
                                dragPanY = nextY
                                currentOnPan(nextX, nextY)
                            },
                        )
                    }
                    .testTag("minimap_canvas"),
            ) {
                val backdropTransform = MiniMapNavigation.computeBackdropTransform(
                    centerX = viewCenterX,
                    centerY = viewCenterY,
                    zoom = state.zoom,
                    rotateWithCamera = state.rotateWithCamera,
                    cameraYawRad = cameraYawRad,
                )
                val backdropModifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        transformOrigin = TransformOrigin.Center
                        scaleX = backdropTransform.scale
                        scaleY = backdropTransform.scale
                        rotationZ = backdropTransform.rotationDeg
                        translationX = backdropTransform.translationFractionX * size.width
                        translationY = backdropTransform.translationFractionY * size.height
                    }
                if (terrainBitmap != null) {
                    Image(
                        bitmap = terrainBitmap,
                        contentDescription = null,
                        contentScale = ContentScale.FillBounds,
                        modifier = backdropModifier,
                    )
                }
                if (backdropUrl != null) {
                    AsyncImage(
                        model = backdropUrl,
                        contentDescription = null,
                        contentScale = ContentScale.FillBounds,
                        modifier = backdropModifier,
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(lp.overlayScrim.copy(alpha = 0.42f)),
                )

                val haloColor = cs.background
                val friendColor = lp.ok
                val blockedColor = cs.outlineVariant
                val residentColor = cs.secondary
                val whisperRingColor = lp.ok.copy(alpha = 0.72f)
                val chatRingColor = cs.primary.copy(alpha = 0.76f)
                val shoutRingColor = cs.tertiary.copy(alpha = 0.68f)
                val propertyLineColor = cs.onSurface.copy(alpha = 0.62f)
                val forSaleFillColor = lp.warn.copy(alpha = 0.34f)
                val auctionFillColor = cs.tertiary.copy(alpha = 0.34f)
                val objectDotColor = cs.onSurfaceVariant.copy(alpha = 0.72f)
                val trackingColor = lp.warn
                val shoutDashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(6f, 4f), 0f) }
                val whisperDashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(3f, 3f), 0f) }
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    val (selfU, selfV) = MiniMapNavigation.projectToNormalized(
                        worldX = selfPos.x,
                        worldY = selfPos.y,
                        centerX = viewCenterX,
                        centerY = viewCenterY,
                        zoom = state.zoom,
                        rotateWithCamera = state.rotateWithCamera,
                        cameraYawRad = cameraYawRad,
                    )
                    val selfPt = Offset(selfU * w, selfV * h)

                    // 2D Parcels for Sale / Auction overlay (rotated quad per 4m cell)
                    if (state.showParcelsForSale && parcelGeometry.forSaleCells.isNotEmpty()) {
                        for (cell in parcelGeometry.forSaleCells) {
                            val (u1, v1) = MiniMapNavigation.projectToNormalized(
                                cell.westX,
                                cell.southY,
                                viewCenterX,
                                viewCenterY,
                                state.zoom,
                                state.rotateWithCamera,
                                cameraYawRad,
                            )
                            val (u2, v2) = MiniMapNavigation.projectToNormalized(
                                cell.eastX,
                                cell.southY,
                                viewCenterX,
                                viewCenterY,
                                state.zoom,
                                state.rotateWithCamera,
                                cameraYawRad,
                            )
                            val (u3, v3) = MiniMapNavigation.projectToNormalized(
                                cell.eastX,
                                cell.northY,
                                viewCenterX,
                                viewCenterY,
                                state.zoom,
                                state.rotateWithCamera,
                                cameraYawRad,
                            )
                            val (u4, v4) = MiniMapNavigation.projectToNormalized(
                                cell.westX,
                                cell.northY,
                                viewCenterX,
                                viewCenterY,
                                state.zoom,
                                state.rotateWithCamera,
                                cameraYawRad,
                            )
                            val minU = minOf(u1, u2, u3, u4)
                            val maxU = maxOf(u1, u2, u3, u4)
                            val minV = minOf(v1, v2, v3, v4)
                            val maxV = maxOf(v1, v2, v3, v4)
                            if (maxU < 0f || minU > 1f || maxV < 0f || minV > 1f) continue
                            val quad = Path().apply {
                                moveTo(u1 * w, v1 * h)
                                lineTo(u2 * w, v2 * h)
                                lineTo(u3 * w, v3 * h)
                                lineTo(u4 * w, v4 * h)
                                close()
                            }
                            drawPath(quad, color = if (cell.isAuction) auctionFillColor else forSaleFillColor)
                        }
                    }

                    // 2D Parcel Property Lines (precomputed merged segments)
                    if (state.showPropertyLines && parcelGeometry.boundarySegments.isNotEmpty()) {
                        for (seg in parcelGeometry.boundarySegments) {
                            val (u1, v1) = MiniMapNavigation.projectToNormalized(
                                seg.x1,
                                seg.y1,
                                viewCenterX,
                                viewCenterY,
                                state.zoom,
                                state.rotateWithCamera,
                                cameraYawRad,
                            )
                            val (u2, v2) = MiniMapNavigation.projectToNormalized(
                                seg.x2,
                                seg.y2,
                                viewCenterX,
                                viewCenterY,
                                state.zoom,
                                state.rotateWithCamera,
                                cameraYawRad,
                            )
                            if ((u1 < -0.1f && u2 < -0.1f) || (u1 > 1.1f && u2 > 1.1f) ||
                                (v1 < -0.1f && v2 < -0.1f) || (v1 > 1.1f && v2 > 1.1f)
                            ) {
                                continue
                            }
                            drawLine(
                                color = propertyLineColor,
                                start = Offset(u1 * w, v1 * h),
                                end = Offset(u2 * w, v2 * h),
                                strokeWidth = 1.4f,
                            )
                        }
                    }

                    // 2D Scene Objects overlay (culled to visible canvas bounds)
                    if (state.showObjects && sceneObjects.isNotEmpty()) {
                        for (obj in sceneObjects) {
                            val (ou, ov) = MiniMapNavigation.projectToNormalized(
                                worldX = obj.x,
                                worldY = obj.y,
                                centerX = viewCenterX,
                                centerY = viewCenterY,
                                zoom = state.zoom,
                                rotateWithCamera = state.rotateWithCamera,
                                cameraYawRad = cameraYawRad,
                            )
                            if (ou !in 0.02f..0.98f || ov !in 0.02f..0.98f) continue
                            drawCircle(color = objectDotColor, radius = 1.8f, center = Offset(ou * w, ov * h))
                        }
                    }

                    // Subtle viewport crosshairs
                    drawLine(lp.trackOutline, Offset(0f, h * 0.5f), Offset(w, h * 0.5f), strokeWidth = 1f)
                    drawLine(lp.trackOutline, Offset(w * 0.5f, 0f), Offset(w * 0.5f, h), strokeWidth = 1f)

                    // Meter-scaled simulator Whisper, Chat, and Shout rings centered on projected user avatar
                    if (state.showChatRings) {
                        val canvasSpanPx = minOf(w, h)
                        if (state.showShoutRing) {
                            val shoutPx = MiniMapNavigation.metersToPixels(chatRanges.shoutMeters, canvasSpanPx, state.zoom)
                            if (shoutPx > 1f) {
                                drawCircle(
                                    color = shoutRingColor,
                                    radius = shoutPx,
                                    center = selfPt,
                                    style = Stroke(width = 1.25f, pathEffect = shoutDashEffect),
                                )
                            }
                        }
                        if (state.showChatRing) {
                            val chatPx = MiniMapNavigation.metersToPixels(chatRanges.sayMeters, canvasSpanPx, state.zoom)
                            if (chatPx > 1f) {
                                drawCircle(
                                    color = chatRingColor,
                                    radius = chatPx,
                                    center = selfPt,
                                    style = Stroke(width = 1.4f),
                                )
                            }
                        }
                        if (state.showWhisperRing) {
                            val whisperPx = MiniMapNavigation.metersToPixels(chatRanges.whisperMeters, canvasSpanPx, state.zoom)
                            if (whisperPx > 1f) {
                                drawCircle(
                                    color = whisperRingColor,
                                    radius = whisperPx,
                                    center = selfPt,
                                    style = Stroke(width = 1.25f, pathEffect = whisperDashEffect),
                                )
                            }
                        }
                    }

                    // Camera FOV cone centered on projected user avatar
                    val coneAngle = if (state.rotateWithCamera) {
                        -PI.toFloat() * 0.5f
                    } else {
                        -cameraYawRad
                    }
                    val coneLen = w * 0.34f
                    val halfFov = 0.42f
                    val conePath = Path().apply {
                        moveTo(selfPt.x, selfPt.y)
                        lineTo(selfPt.x + cos(coneAngle - halfFov) * coneLen, selfPt.y + sin(coneAngle - halfFov) * coneLen)
                        lineTo(selfPt.x + cos(coneAngle + halfFov) * coneLen, selfPt.y + sin(coneAngle + halfFov) * coneLen)
                        close()
                    }
                    drawPath(conePath, color = cs.primary.copy(alpha = 0.22f))

                    // Active Waypoint Beacon
                    state.activeWaypoint?.let { wp ->
                        val (wu, wv) = MiniMapNavigation.projectToNormalized(
                            worldX = wp.x,
                            worldY = wp.y,
                            centerX = viewCenterX,
                            centerY = viewCenterY,
                            zoom = state.zoom,
                            rotateWithCamera = state.rotateWithCamera,
                            cameraYawRad = cameraYawRad,
                        )
                        val wpPt = Offset(wu.coerceIn(0.05f, 0.95f) * w, wv.coerceIn(0.05f, 0.95f) * h)
                        drawLine(cs.tertiary.copy(alpha = 0.65f), selfPt, wpPt, strokeWidth = 2f)
                        drawCircle(cs.tertiary, radius = 5f, center = wpPt)
                    }

                    // Live tracked resident indicator line & reticle
                    val trackedPip = state.trackedAvatarId?.let { id -> pips.firstOrNull { it.id == id } }
                    if (trackedPip != null) {
                        val (tu, tv) = MiniMapNavigation.projectToNormalized(
                            worldX = trackedPip.x,
                            worldY = trackedPip.y,
                            centerX = viewCenterX,
                            centerY = viewCenterY,
                            zoom = state.zoom,
                            rotateWithCamera = state.rotateWithCamera,
                            cameraYawRad = cameraYawRad,
                        )
                        val clampedTrackPt = Offset(tu.coerceIn(0.05f, 0.95f) * w, tv.coerceIn(0.05f, 0.95f) * h)
                        drawLine(
                            color = trackingColor.copy(alpha = 0.85f),
                            start = selfPt,
                            end = clampedTrackPt,
                            strokeWidth = 2f,
                        )
                        drawCircle(
                            color = trackingColor,
                            radius = 9f,
                            center = clampedTrackPt,
                            style = Stroke(width = 2f),
                        )
                    }

                    // Relationship- and altitude-coded nearby avatar pips
                    for (pip in pips) {
                        val (u, v) = MiniMapNavigation.projectToNormalized(
                            worldX = pip.x,
                            worldY = pip.y,
                            centerX = viewCenterX,
                            centerY = viewCenterY,
                            zoom = state.zoom,
                            rotateWithCamera = state.rotateWithCamera,
                            cameraYawRad = cameraYawRad,
                        )
                        if (u !in 0.04f..0.96f || v !in 0.04f..0.96f) continue
                        val pt = Offset(u * w, v * h)
                        val isSelected = selectedPip?.id == pip.id
                        if (isSelected) {
                            val ringColor = when (pip.relationship) {
                                MiniMapRelationshipKind.FRIEND -> friendColor
                                MiniMapRelationshipKind.BLOCKED -> blockedColor
                                MiniMapRelationshipKind.RESIDENT -> residentColor
                            }
                            drawCircle(color = haloColor.copy(alpha = 0.72f), radius = 11f, center = pt)
                            drawCircle(color = ringColor, radius = 11f, center = pt, style = Stroke(width = 2.2f))
                        }

                        when (pip.relationship) {
                            MiniMapRelationshipKind.FRIEND -> {
                                val haloPath = Path().apply {
                                    moveTo(pt.x, pt.y - 7.5f)
                                    lineTo(pt.x + 7.5f, pt.y)
                                    lineTo(pt.x, pt.y + 7.5f)
                                    lineTo(pt.x - 7.5f, pt.y)
                                    close()
                                }
                                val diamondPath = Path().apply {
                                    moveTo(pt.x, pt.y - 5.5f)
                                    lineTo(pt.x + 5.5f, pt.y)
                                    lineTo(pt.x, pt.y + 5.5f)
                                    lineTo(pt.x - 5.5f, pt.y)
                                    close()
                                }
                                drawPath(haloPath, color = haloColor)
                                drawPath(diamondPath, color = friendColor)
                                drawPath(diamondPath, color = haloColor, style = Stroke(width = 1f))
                                drawPipAltitudeCaret(pt = pt, altitude = pip.altitude, color = friendColor, offsetPx = 8.5f)
                            }

                            MiniMapRelationshipKind.BLOCKED -> {
                                val haloHalf = 6.5f
                                val half = 5f
                                drawRect(
                                    color = haloColor,
                                    topLeft = Offset(pt.x - haloHalf, pt.y - haloHalf),
                                    size = Size(haloHalf * 2f, haloHalf * 2f),
                                )
                                drawRect(
                                    color = blockedColor,
                                    topLeft = Offset(pt.x - half, pt.y - half),
                                    size = Size(half * 2f, half * 2f),
                                    style = Stroke(width = 1.75f),
                                )
                                val cross = 3.2f
                                drawLine(
                                    color = blockedColor,
                                    start = Offset(pt.x - cross, pt.y - cross),
                                    end = Offset(pt.x + cross, pt.y + cross),
                                    strokeWidth = 1.75f,
                                )
                                drawLine(
                                    color = blockedColor,
                                    start = Offset(pt.x + cross, pt.y - cross),
                                    end = Offset(pt.x - cross, pt.y + cross),
                                    strokeWidth = 1.75f,
                                )
                                drawPipAltitudeCaret(pt = pt, altitude = pip.altitude, color = blockedColor, offsetPx = 8f)
                            }

                            MiniMapRelationshipKind.RESIDENT -> {
                                when (pip.altitude) {
                                    AltitudeRelation.LEVEL -> {
                                        drawCircle(haloColor, radius = 5.5f, center = pt)
                                        drawCircle(residentColor, radius = 4f, center = pt)
                                    }

                                    AltitudeRelation.ABOVE -> {
                                        val haloTri = Path().apply {
                                            moveTo(pt.x, pt.y - 6.8f)
                                            lineTo(pt.x - 6f, pt.y + 5.2f)
                                            lineTo(pt.x + 6f, pt.y + 5.2f)
                                            close()
                                        }
                                        val tri = Path().apply {
                                            moveTo(pt.x, pt.y - 5f)
                                            lineTo(pt.x - 4.5f, pt.y + 4f)
                                            lineTo(pt.x + 4.5f, pt.y + 4f)
                                            close()
                                        }
                                        drawPath(haloTri, color = haloColor)
                                        drawPath(tri, color = residentColor)
                                    }

                                    AltitudeRelation.BELOW -> {
                                        val haloTri = Path().apply {
                                            moveTo(pt.x, pt.y + 6.8f)
                                            lineTo(pt.x - 6f, pt.y - 5.2f)
                                            lineTo(pt.x + 6f, pt.y - 5.2f)
                                            close()
                                        }
                                        val tri = Path().apply {
                                            moveTo(pt.x, pt.y + 5f)
                                            lineTo(pt.x - 4.5f, pt.y - 4f)
                                            lineTo(pt.x + 4.5f, pt.y - 4f)
                                            close()
                                        }
                                        drawPath(haloTri, color = haloColor)
                                        drawPath(tri, color = residentColor)
                                    }
                                }
                            }
                        }
                    }

                    // Self dot at projected user avatar position
                    if (selfU in -0.05f..1.05f && selfV in -0.05f..1.05f) {
                        drawCircle(haloColor, radius = 6.5f, center = selfPt)
                        drawCircle(cs.primary, radius = 5f, center = selfPt)
                        drawCircle(cs.onPrimary, radius = 2f, center = selfPt)
                    }
                }
            }

            if (selectedPip != null) {
                val distMeters = hypot(
                    (selectedPip.x - selfPos.x).toDouble(),
                    (selectedPip.y - selfPos.y).toDouble(),
                ).roundToInt()
                val isTracked = state.trackedAvatarId == selectedPip.id
                MinimapResidentCalloutPill(
                    pip = selectedPip,
                    distanceMeters = distMeters,
                    selfPosZ = selfPos.z,
                    rlvaCanShowNames = rlvaCanShowNames,
                    rlvaCanShowLocation = rlvaCanShowLocation,
                    isTracked = isTracked,
                    onWalk = {
                        onTapWalk(selectedPip.x, selectedPip.y)
                        selectedPipId = null
                    },
                    onTeleport = {
                        if (onTeleportToAvatar != null) {
                            onTeleportToAvatar(selectedPip)
                        } else {
                            onLongPressTeleport(selectedPip.x, selectedPip.y)
                        }
                        selectedPipId = null
                    },
                    onFocusAvatar = {
                        onFocusAvatar(selectedPip)
                        selectedPipId = null
                    },
                    onOpenProfile = {
                        onOpenProfile(selectedPip)
                        selectedPipId = null
                    },
                    onStartIm = {
                        onStartIm(selectedPip)
                        selectedPipId = null
                    },
                    onToggleTracking = {
                        if (isTracked) {
                            onStopTracking()
                        } else {
                            onStartTracking(selectedPip)
                        }
                        selectedPipId = null
                    },
                    onDismiss = { selectedPipId = null },
                )
            }

            if (state.isPanned) {
                ThemedHudChip(
                    label = stringResource(R.string.world_minimap_recenter),
                    icon = Icons.Filled.MyLocation,
                    active = true,
                    accent = cs.primary,
                    onClick = onRecenter,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("minimap_recenter_button"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ThemedHudChip(
                    label = state.zoom.label,
                    onClick = onCycleZoom,
                    accent = cs.primary,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("minimap_zoom_button"),
                )
                ThemedHudChip(
                    label = if (state.rotateWithCamera) "Cam" else "N↑",
                    icon = Icons.Filled.Explore,
                    checked = !state.rotateWithCamera,
                    stateDescription = if (state.rotateWithCamera) "Rotate with camera" else "North up",
                    accent = cs.primary,
                    onClick = onToggleRotate,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("minimap_rotate_button"),
                )
            }

            Text(
                text = stringResource(R.string.world_world_minimap_tap_walk_hold_tp),
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
    }
}

private fun DrawScope.drawPipAltitudeCaret(
    pt: Offset,
    altitude: AltitudeRelation,
    color: Color,
    offsetPx: Float,
) {
    when (altitude) {
        AltitudeRelation.LEVEL -> Unit

        AltitudeRelation.ABOVE -> {
            val yTip = pt.y - offsetPx - 3f
            val yBase = pt.y - offsetPx
            drawLine(color, Offset(pt.x - 3f, yBase), Offset(pt.x, yTip), strokeWidth = 1.5f)
            drawLine(color, Offset(pt.x, yTip), Offset(pt.x + 3f, yBase), strokeWidth = 1.5f)
        }

        AltitudeRelation.BELOW -> {
            val yTip = pt.y + offsetPx + 3f
            val yBase = pt.y + offsetPx
            drawLine(color, Offset(pt.x - 3f, yBase), Offset(pt.x, yTip), strokeWidth = 1.5f)
            drawLine(color, Offset(pt.x, yTip), Offset(pt.x + 3f, yBase), strokeWidth = 1.5f)
        }
    }
}

@Composable
private fun MinimapResidentCalloutPill(
    pip: MiniMapAvatarPip,
    distanceMeters: Int,
    selfPosZ: Float,
    rlvaCanShowNames: Boolean,
    rlvaCanShowLocation: Boolean,
    isTracked: Boolean,
    onWalk: () -> Unit,
    onTeleport: () -> Unit,
    onFocusAvatar: () -> Unit,
    onOpenProfile: () -> Unit,
    onStartIm: () -> Unit,
    onToggleTracking: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val look = LocalLinkpointLook.current
    val displayName = MinimapAccessibility.displayNameForPip(pip, rlvaCanShowNames)
    val badgeLabel = MinimapAccessibility.relationshipLabel(pip.relationship)
    val badgeColor = when (pip.relationship) {
        MiniMapRelationshipKind.FRIEND -> lp.ok
        MiniMapRelationshipKind.BLOCKED -> cs.onSurfaceVariant
        MiniMapRelationshipKind.RESIDENT -> cs.onSurfaceVariant
    }
    val deltaMeters = abs((pip.z - selfPosZ).roundToInt()).coerceAtLeast(1)
    val altitudeStatusText = when (pip.altitude) {
        AltitudeRelation.ABOVE -> stringResource(R.string.world_minimap_altitude_above, deltaMeters)
        AltitudeRelation.BELOW -> stringResource(R.string.world_minimap_altitude_below, deltaMeters)
        AltitudeRelation.LEVEL -> stringResource(R.string.world_minimap_altitude_level)
    }
    val metadataText = MinimapAccessibility.formatCalloutMetadata(
        distanceMeters = distanceMeters,
        altitude = pip.altitude,
        altitudeStatusText = altitudeStatusText,
        relationshipLabel = badgeLabel,
        rlvaCanShowLocation = rlvaCanShowLocation,
    )
    val walkLabel = stringResource(R.string.world_minimap_callout_walk)
    val tpLabel = stringResource(R.string.world_minimap_callout_tp)
    val lookAtLabel = stringResource(R.string.social_people_look_at)
    val profileLabel = stringResource(R.string.social_people_profile)
    val imLabel = stringResource(R.string.world_minimap_callout_im)
    val trackLabel = stringResource(
        if (isTracked) R.string.world_minimap_stop_tracking else R.string.world_minimap_track,
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("minimap_resident_callout"),
        shape = look.tileShape,
        color = cs.surfaceContainerHigh.copy(alpha = 0.90f),
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = metadataText,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ThemedIconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("minimap_callout_dismiss_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.world_minimap_callout_dismiss_cd),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ThemedHudChip(
                    label = walkLabel,
                    onClick = onWalk,
                    accent = cs.secondary,
                    accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                        walkLabel,
                        displayName,
                        "resident",
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("minimap_callout_walk_button"),
                )
                ThemedHudChip(
                    label = tpLabel,
                    onClick = onTeleport,
                    accent = cs.primary,
                    active = true,
                    accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                        tpLabel,
                        displayName,
                        "resident",
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("minimap_callout_tp_button"),
                )
            }
            ThemedFlowActionRow(
                horizontalSpacing = 6.dp,
                verticalSpacing = 6.dp,
            ) {
                ThemedHudChip(
                    label = lookAtLabel,
                    icon = Icons.Filled.CenterFocusStrong,
                    onClick = onFocusAvatar,
                    accent = cs.primary,
                    accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                        lookAtLabel,
                        displayName,
                        "resident",
                    ),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("minimap_callout_cam_button"),
                )
                ThemedHudChip(
                    label = profileLabel,
                    icon = Icons.Filled.Info,
                    onClick = onOpenProfile,
                    accent = cs.primary,
                    accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                        profileLabel,
                        displayName,
                        "resident",
                    ),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("minimap_callout_profile_button"),
                )
                ThemedHudChip(
                    label = imLabel,
                    icon = Icons.AutoMirrored.Filled.Chat,
                    onClick = onStartIm,
                    accent = cs.primary,
                    accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                        imLabel,
                        displayName,
                        "resident",
                    ),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("minimap_callout_im_button"),
                )
                ThemedHudChip(
                    label = trackLabel,
                    icon = if (isTracked) Icons.Filled.Stop else Icons.Filled.MyLocation,
                    active = isTracked,
                    checked = isTracked,
                    onClick = onToggleTracking,
                    accent = if (isTracked) lp.warn else cs.primary,
                    accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                        trackLabel,
                        displayName,
                        "resident",
                    ),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("minimap_callout_track_button"),
                )
            }
        }
    }
}

/**
 * Compact **Compass & Waypoint Autopilot Strip** displayed while walking to a Mini-Map or MCP target.
 */
@Composable
fun WaypointAutopilotStrip(
    selfPos: Vec3,
    waypoint: WaypointTarget?,
    autoPilotState: AutoPilotState,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tracker = remember { AutoPilotAnnouncementTracker() }
    var liveAnnouncement by remember { mutableStateOf("") }
    val snapshot = AutoPilotAnnouncementHelper.snapshotForWaypoint(waypoint, autoPilotState)
    LaunchedEffect(snapshot.key) {
        tracker.onTransition(snapshot)?.let { liveAnnouncement = it }
    }
    TransitionPoliteAnnouncer(
        announcement = liveAnnouncement,
        modifier = Modifier.testTag("waypoint_autopilot_live_status"),
    )
    if (autoPilotState is AutoPilotState.Idle && waypoint == null) return
    val cs = MaterialTheme.colorScheme
    val step = waypoint?.let { MiniMapNavigation.solveAutopilotStep(selfPos, it) }
    val statusText = when {
        step != null -> "${step.distanceMeters.roundToInt()}m ${step.cardinal} · ${waypoint.label ?: "(${waypoint.x.roundToInt()}, ${waypoint.y.roundToInt()})"}"
        else -> "Autopilot Active"
    }

    ThemedHudSurface(
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("world_autopilot_strip"),
        accentColor = cs.tertiary,
        containerColorOverride = cs.tertiaryContainer,
        contentColorOverride = cs.onTertiaryContainer,
        borderOverride = BorderStroke(1.dp, cs.tertiary),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(Icons.Filled.Navigation, contentDescription = "Autopilot Waypoint", modifier = Modifier.size(16.dp))
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            ThemedIconButton(
                onClick = onStop,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("autopilot_stop_button"),
            ) {
                Icon(Icons.Filled.Stop, contentDescription = "Stop Autopilot", modifier = Modifier.size(18.dp))
            }
        }
    }
}
