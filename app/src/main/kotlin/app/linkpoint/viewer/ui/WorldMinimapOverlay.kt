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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Landscape
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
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
import androidx.compose.ui.platform.LocalContext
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import app.linkpoint.core.model.AutoPilotState
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.ParcelOverlayGrid
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.parcel.ParcelOverlayColors
import app.linkpoint.core.parcel.ParcelOverlayFlags
import app.linkpoint.core.parcel.ParcelOverlaySnapshot
import app.linkpoint.core.scene.AltitudeRelation
import app.linkpoint.core.scene.MiniMapAvatarPip
import app.linkpoint.core.scene.MiniMapChatRanges
import app.linkpoint.core.scene.MiniMapMarkColor
import app.linkpoint.core.scene.MiniMapNavigation
import app.linkpoint.core.scene.MiniMapObjectDot
import app.linkpoint.core.scene.MiniMapRelationshipKind
import app.linkpoint.core.scene.MiniMapState
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WaypointTarget
import app.linkpoint.core.tools.ContactSetState
import app.linkpoint.core.tools.MapTiles
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LinkpointColors
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.MINIMAP_OVERLAY_SCRIM_ALPHA
import app.linkpoint.viewer.theme.MapCartographicPalette
import app.linkpoint.viewer.theme.mapCartographicPalette
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.AutoPilotAnnouncementHelper
import app.linkpoint.viewer.ui.components.AutoPilotAnnouncementTracker
import app.linkpoint.viewer.ui.components.NonModalPanelFocusEffect
import app.linkpoint.viewer.ui.components.ThemedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedHudSurface
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.TransitionPoliteAnnouncer
import app.linkpoint.viewer.ui.components.autoPilotAnnouncementLabels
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
import app.linkpoint.core.parcel.ParcelOverlayGrid as ParcelOverlayRenderGrid

internal object MinimapAccessibility {
    const val REGION_CENTER_COORD = 128f
    const val MASKED_RESIDENT_NAME = "A resident"

    fun displayNameForPip(
        pip: MiniMapAvatarPip,
        rlvaCanShowNames: Boolean,
        context: android.content.Context? = null,
        maskedName: String = MASKED_RESIDENT_NAME,
    ): String = if (!rlvaCanShowNames) {
        context?.getString(R.string.world_minimap_masked_resident_name) ?: maskedName
    } else {
        pip.name.takeIf { it.isNotBlank() }
            ?: context?.getString(app.linkpoint.viewer.R.string.world_minimap_resident_fallback)
            ?: "Resident"
    }

    fun relationshipLabel(
        relationship: MiniMapRelationshipKind,
        friendLabel: String = "Friend",
        blockedLabel: String = "Blocked",
        residentLabel: String = "Resident",
    ): String = when (relationship) {
        MiniMapRelationshipKind.FRIEND -> friendLabel
        MiniMapRelationshipKind.BLOCKED -> blockedLabel
        MiniMapRelationshipKind.RESIDENT -> residentLabel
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
    ): UiText {
        val avatarLabel = UiText.PluralResource(R.plurals.world_minimap_nearby_avatars, pipCount, pipCount)
        val roleBreakdown: UiText? = when {
            friendCount > 0 && blockedCount > 0 -> UiText.StringResource(
                R.string.social_radar_list_join,
                UiText.PluralResource(R.plurals.world_minimap_friend_count, friendCount, friendCount),
                UiText.PluralResource(R.plurals.world_minimap_blocked_count, blockedCount, blockedCount),
            )

            friendCount > 0 -> UiText.PluralResource(R.plurals.world_minimap_friend_count, friendCount, friendCount)

            blockedCount > 0 -> UiText.PluralResource(R.plurals.world_minimap_blocked_count, blockedCount, blockedCount)

            else -> null
        }
        return if (rlvaCanShowLocation) {
            if (roleBreakdown != null) {
                UiText.StringResource(
                    R.string.world_minimap_cd_with_location_roles,
                    selfPos.x.roundToInt(),
                    selfPos.y.roundToInt(),
                    zoomLabel,
                    avatarLabel,
                    roleBreakdown,
                )
            } else {
                UiText.StringResource(
                    R.string.world_minimap_cd_with_location,
                    selfPos.x.roundToInt(),
                    selfPos.y.roundToInt(),
                    zoomLabel,
                    avatarLabel,
                )
            }
        } else {
            if (roleBreakdown != null) {
                UiText.StringResource(
                    R.string.world_minimap_cd_restricted_roles,
                    zoomLabel,
                    avatarLabel,
                    roleBreakdown,
                )
            } else {
                UiText.StringResource(
                    R.string.world_minimap_cd_restricted,
                    zoomLabel,
                    avatarLabel,
                )
            }
        }
    }

    fun formatStateDescription(
        rotateWithCamera: Boolean,
        activeWaypoint: WaypointTarget?,
        rlvaCanShowLocation: Boolean,
        cameraUpLabel: String = "Camera-up",
        northUpLabel: String = "North-up",
        formatWithWaypoint: (String, String) -> String = { orientation, target ->
            "$orientation, waypoint $target"
        },
        formatWithWaypointActive: (String) -> String = { orientation ->
            "$orientation, waypoint active"
        },
    ): String {
        val orientation = if (rotateWithCamera) cameraUpLabel else northUpLabel
        val waypoint = activeWaypoint ?: return orientation
        return if (rlvaCanShowLocation) {
            val target =
                waypoint.label?.takeIf { it.isNotBlank() }
                    ?: "${waypoint.x.roundToInt()}, ${waypoint.y.roundToInt()}"
            formatWithWaypoint(orientation, target)
        } else {
            formatWithWaypointActive(orientation)
        }
    }

    fun findNearestPip(pips: List<MiniMapAvatarPip>, selfPos: Vec3): MiniMapAvatarPip? = pips.minByOrNull { pip ->
        hypot((pip.x - selfPos.x).toDouble(), (pip.y - selfPos.y).toDouble())
    }

    data class MinimapCanvasSemanticsLabels(
        val walkToCenter: String = "Walk to region center",
        val teleportToCenter: String = "Teleport to region center",
        val nearestAvatarFallback: String = "nearest avatar",
        val formatInspectTarget: (String) -> String = { "Inspect $it" },
        val formatWalkTarget: (String) -> String = { "Walk to $it" },
        val formatTeleportTarget: (String) -> String = { "Teleport to $it" },
    ) {
        companion object {
            val DEFAULT = MinimapCanvasSemanticsLabels()
        }
    }

    @Composable
    fun localizedCanvasSemanticsLabels(): MinimapCanvasSemanticsLabels {
        val res = LocalContext.current.resources
        return MinimapCanvasSemanticsLabels(
            walkToCenter = stringResource(R.string.world_minimap_action_walk_center),
            teleportToCenter = stringResource(R.string.world_minimap_action_teleport_center),
            nearestAvatarFallback = stringResource(R.string.world_minimap_nearest_avatar_fallback),
            formatInspectTarget = { target -> res.getString(R.string.world_minimap_action_inspect_target, target) },
            formatWalkTarget = { target -> res.getString(R.string.world_minimap_action_walk_target, target) },
            formatTeleportTarget = { target -> res.getString(R.string.world_minimap_action_teleport_target, target) },
        )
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
        labels: MinimapCanvasSemanticsLabels = MinimapCanvasSemanticsLabels.DEFAULT,
        maskedResidentName: String = MASKED_RESIDENT_NAME,
        panNorthLabel: String = "Pan north",
        panSouthLabel: String = "Pan south",
        panEastLabel: String = "Pan east",
        panWestLabel: String = "Pan west",
        onPanNorth: (() -> Unit)? = null,
        onPanSouth: (() -> Unit)? = null,
        onPanEast: (() -> Unit)? = null,
        onPanWest: (() -> Unit)? = null,
    ): SemanticsPropertyReceiver.() -> Unit = {
        contentDescription = description
        stateDescription = state
        customActions = buildList {
            add(
                CustomAccessibilityAction(labels.walkToCenter) {
                    onWalkToCenter()
                    true
                },
            )
            add(
                CustomAccessibilityAction(labels.teleportToCenter) {
                    onTeleportToCenter()
                    true
                },
            )
            if (nearestPip != null) {
                val targetName = if (!rlvaCanShowNames) {
                    maskedResidentName
                } else {
                    nearestPip.name.takeIf { it.isNotBlank() } ?: labels.nearestAvatarFallback
                }
                if (onSelectNearest != null) {
                    add(
                        CustomAccessibilityAction(labels.formatInspectTarget(targetName)) {
                            onSelectNearest(nearestPip)
                            true
                        },
                    )
                }
                if (onWalkToNearest != null) {
                    add(
                        CustomAccessibilityAction(labels.formatWalkTarget(targetName)) {
                            onWalkToNearest(nearestPip)
                            true
                        },
                    )
                }
                if (onTeleportToNearest != null) {
                    add(
                        CustomAccessibilityAction(labels.formatTeleportTarget(targetName)) {
                            onTeleportToNearest(nearestPip)
                            true
                        },
                    )
                }
            }
            if (onPanNorth != null) {
                add(
                    CustomAccessibilityAction(panNorthLabel) {
                        onPanNorth()
                        true
                    },
                )
            }
            if (onPanSouth != null) {
                add(
                    CustomAccessibilityAction(panSouthLabel) {
                        onPanSouth()
                        true
                    },
                )
            }
            if (onPanEast != null) {
                add(
                    CustomAccessibilityAction(panEastLabel) {
                        onPanEast()
                        true
                    },
                )
            }
            if (onPanWest != null) {
                add(
                    CustomAccessibilityAction(panWestLabel) {
                        onPanWest()
                        true
                    },
                )
            }
        }
    }

    fun handleMinimapKeyEvent(
        key: Key,
        type: KeyEventType,
        isShiftPressed: Boolean,
        onWalk: () -> Unit,
        onTeleport: () -> Unit,
        onPanNorth: (() -> Unit)? = null,
        onPanSouth: (() -> Unit)? = null,
        onPanEast: (() -> Unit)? = null,
        onPanWest: (() -> Unit)? = null,
    ): Boolean {
        if (type != KeyEventType.KeyDown) return false
        return when (key) {
            Key.Enter, Key.Spacebar, Key.DirectionCenter -> {
                if (isShiftPressed) onTeleport() else onWalk()
                true
            }

            Key.DirectionUp -> onPanNorth?.let {
                it()
                true
            } ?: false

            Key.DirectionDown -> onPanSouth?.let {
                it()
                true
            } ?: false

            Key.DirectionRight -> onPanEast?.let {
                it()
                true
            } ?: false

            Key.DirectionLeft -> onPanWest?.let {
                it()
                true
            } ?: false

            else -> false
        }
    }
}

internal class MinimapPerfProbe {
    var overlayCompositions: Int = 0
    var headerCompositions: Int = 0
    var menuCompositions: Int = 0
    var bottomChipsCompositions: Int = 0
    var radarCanvasDraws: Int = 0
    var parcelGridRenders: Int = 0
    var parcelOverlayDraws: Int = 0
}

internal val LocalMinimapPerfProbe = staticCompositionLocalOf<MinimapPerfProbe?> { null }

internal data class ParcelOverlayCacheKey(
    val version: Int,
    val receivedChunkMask: Int,
    val showLandOwners: Boolean,
    val showPropertyLines: Boolean,
    val zoomScaleBucket: Int,
    val widthPx: Int,
    val heightPx: Int,
)

internal class MinimapParcelOverlayCache {
    private val propertyLineColor = Color(ParcelOverlayColors.toArgb(ParcelOverlayColors.PROPERTY_LINE, alphaOverride = 0.92f))
    private val ownershipPalette = Array(6) { code ->
        Color(ParcelOverlayColors.toArgb(ParcelOverlayColors.ownershipRgba(code), alphaOverride = 0.36f))
    }
    private val drawScope = CanvasDrawScope()
    private var cachedKey: ParcelOverlayCacheKey? = null
    private var cachedBitmap: ImageBitmap? = null

    var renderCount: Int = 0
        private set

    fun getOrRender(
        snapshot: ParcelOverlaySnapshot,
        showLandOwners: Boolean,
        showPropertyLines: Boolean,
        zoomScale: Float,
        widthPx: Int,
        heightPx: Int,
        density: Density,
        layoutDirection: LayoutDirection,
        onGridRender: (() -> Unit)? = null,
    ): ImageBitmap? {
        if (widthPx <= 0 || heightPx <= 0) return null
        val safeScale = zoomScale.coerceAtLeast(0.5f)
        val key = ParcelOverlayCacheKey(
            version = snapshot.version,
            receivedChunkMask = snapshot.receivedChunkMask,
            showLandOwners = showLandOwners,
            showPropertyLines = showPropertyLines,
            zoomScaleBucket = (safeScale * 100f).roundToInt(),
            widthPx = widthPx,
            heightPx = heightPx,
        )
        if (key == cachedKey && cachedBitmap != null) {
            return cachedBitmap
        }
        val bitmap = createBitmap(widthPx, heightPx).asImageBitmap()
        val canvas = androidx.compose.ui.graphics.Canvas(bitmap)
        val w = widthPx.toFloat()
        val h = heightPx.toFloat()
        val gridSize = ParcelOverlayRenderGrid.GRID_SIZE
        val cellW = w / gridSize
        val cellH = h / gridSize
        val strokePx = (1.25f / safeScale).coerceIn(0.6f, 2.5f)
        drawScope.draw(
            density = density,
            layoutDirection = layoutDirection,
            canvas = canvas,
            size = Size(w, h),
        ) {
            for (cy in 0 until gridSize) {
                val top = (gridSize - 1 - cy) * cellH
                val bottom = top + cellH
                for (cx in 0 until gridSize) {
                    val cell = snapshot.cellAt(cx, cy)
                    val left = cx * cellW
                    if (showLandOwners && snapshot.receivedChunkMask != 0) {
                        val code = ParcelOverlayFlags.ownershipCode(cell)
                        if (code in ownershipPalette.indices) {
                            drawRect(
                                color = ownershipPalette[code],
                                topLeft = Offset(left, top),
                                size = Size(cellW, cellH),
                            )
                        }
                    }
                    if (showPropertyLines) {
                        if (ParcelOverlayFlags.hasWestLine(cell)) {
                            drawLine(
                                color = propertyLineColor,
                                start = Offset(left, top),
                                end = Offset(left, bottom),
                                strokeWidth = strokePx,
                            )
                        }
                        if (ParcelOverlayFlags.hasSouthLine(cell)) {
                            drawLine(
                                color = propertyLineColor,
                                start = Offset(left, bottom),
                                end = Offset(left + cellW, bottom),
                                strokeWidth = strokePx,
                            )
                        }
                    }
                }
            }
        }
        renderCount++
        onGridRender?.invoke()
        cachedKey = key
        cachedBitmap = bitmap
        return bitmap
    }
}

private data class QuantizedSelfPos(
    val x: Int,
    val y: Int,
    val z: Int,
)

private data class MinimapAccessibilitySnapshot(
    val nearestPip: MiniMapAvatarPip?,
    val description: String,
    val stateDescription: String,
)

/**
 * Floating 3D Mini-Map HUD overlay modeled on Firestorm & Lumiya:
 * - Translucent radar canvas with aligned region map tile or procedural terrain backdrop, camera FOV cone, and rotating/North-up modes
 * - Relationship- and altitude-coded avatar pips (friend diamond, blocked crossed square, resident `▲`/`●`/`▼`)
 * - Tap an avatar pip to inspect with Walk/TP callout pill; tap empty terrain to walk via autopilot; long-press to local teleport
 * - Respects RLVa `@showminimap=n`, `@showloc=n`, and `@shownames=n`
 *
 * Backward-compatible overload accepting raw [selfPos] and [cameraYawRad] values.
 */
private val MINIMAP_MIN_COORDS_WIDTH_DP: Dp = 80.dp
private val MINIMAP_HEADER_BUTTON_WIDTH_DP: Dp = 48.dp

/**
 * Returns `true` when keeping the coordinate label on the same row as the minimap header
 * icon buttons would leave less than `80.dp * fontScale` of horizontal width for the
 * coordinate readout.
 */
internal fun shouldStackMinimapHeader(
    containerWidthDp: Dp,
    fontScale: Float,
    buttonCount: Int = 2,
    horizontalPaddingDp: Dp = 16.dp,
): Boolean {
    val remainingWidthDp = containerWidthDp - horizontalPaddingDp - (MINIMAP_HEADER_BUTTON_WIDTH_DP * buttonCount)
    val requiredWidthDp = MINIMAP_MIN_COORDS_WIDTH_DP * fontScale.coerceAtLeast(1f)
    return remainingWidthDp < requiredWidthDp
}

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
    parcelOverlaySnapshot: ParcelOverlaySnapshot? = null,
    showPropertyLines: Boolean = false,
    showLandOwners: Boolean = false,
    friendIds: Set<UUID> = emptySet(),
    mutedIds: Set<UUID> = emptySet(),
    contactSetState: ContactSetState = ContactSetState.EMPTY,
    avatarMarkColors: Map<UUID, MiniMapMarkColor> = emptyMap(),
    onSetAvatarMarkColor: (UUID, MiniMapMarkColor) -> Unit = { _, _ -> },
    onClearAvatarMarkColor: (UUID) -> Unit = {},
    onClearAllAvatarMarkColors: () -> Unit = {},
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
    val selfPosState = rememberUpdatedState(selfPos)
    val cameraYawRadState = rememberUpdatedState(cameraYawRad)
    WorldMinimapOverlay(
        state = state,
        selfPosState = selfPosState,
        selfId = selfId,
        cameraYawRadState = cameraYawRadState,
        nearbyAvatars = nearbyAvatars,
        rlvaCanShowMinimap = rlvaCanShowMinimap,
        rlvaCanShowLocation = rlvaCanShowLocation,
        onTapWalk = onTapWalk,
        onLongPressTeleport = onLongPressTeleport,
        onCycleZoom = onCycleZoom,
        onToggleRotate = onToggleRotate,
        onClose = onClose,
        modifier = modifier,
        compact = compact,
        canvasSizeOverride = canvasSizeOverride,
        collapsedToPill = collapsedToPill,
        restoreFocusRequester = restoreFocusRequester,
        rlvaCanShowNames = rlvaCanShowNames,
        region = region,
        mapServerUrl = mapServerUrl,
        terrainTileBitmapFlow = terrainTileBitmapFlow,
        parcelOverlaySnapshot = parcelOverlaySnapshot,
        showPropertyLines = showPropertyLines,
        showLandOwners = showLandOwners,
        friendIds = friendIds,
        mutedIds = mutedIds,
        contactSetState = contactSetState,
        avatarMarkColors = avatarMarkColors,
        onSetAvatarMarkColor = onSetAvatarMarkColor,
        onClearAvatarMarkColor = onClearAvatarMarkColor,
        onClearAllAvatarMarkColors = onClearAllAvatarMarkColors,
        onTeleportToAvatar = onTeleportToAvatar,
        onFocusAvatar = onFocusAvatar,
        onOpenProfile = onOpenProfile,
        onStartIm = onStartIm,
        chatRanges = chatRanges,
        parcelOverlay = parcelOverlay,
        sceneObjects = sceneObjects,
        onPan = onPan,
        onRecenter = onRecenter,
        onToggleAutoCenter = onToggleAutoCenter,
        onToggleChatRings = onToggleChatRings,
        onToggleWhisperRing = onToggleWhisperRing,
        onToggleChatRing = onToggleChatRing,
        onToggleShoutRing = onToggleShoutRing,
        onToggleShowObjects = onToggleShowObjects,
        onToggleShowPropertyLines = onToggleShowPropertyLines,
        onToggleShowParcelsForSale = onToggleShowParcelsForSale,
        onStartTracking = onStartTracking,
        onStopTracking = onStopTracking,
        onOpenAboutLand = onOpenAboutLand,
        onOpenWorldMap = onOpenWorldMap,
    )
}

/**
 * Floating 3D Mini-Map HUD overlay accepting [State] holders for [selfPosState] and
 * [cameraYawRadState] so high-frequency pose and yaw updates stay in the draw/graphics-layer
 * and pointer-input phases without recomposing the surrounding HUD chrome.
 */
@Composable
fun WorldMinimapOverlay(
    state: MiniMapState,
    selfPosState: State<Vec3>,
    selfId: UUID?,
    cameraYawRadState: State<Float>,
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
    parcelOverlaySnapshot: ParcelOverlaySnapshot? = null,
    showPropertyLines: Boolean = false,
    showLandOwners: Boolean = false,
    friendIds: Set<UUID> = emptySet(),
    mutedIds: Set<UUID> = emptySet(),
    contactSetState: ContactSetState = ContactSetState.EMPTY,
    avatarMarkColors: Map<UUID, MiniMapMarkColor> = emptyMap(),
    onSetAvatarMarkColor: (UUID, MiniMapMarkColor) -> Unit = { _, _ -> },
    onClearAvatarMarkColor: (UUID) -> Unit = {},
    onClearAllAvatarMarkColors: () -> Unit = {},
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
    val perfProbe = LocalMinimapPerfProbe.current
    perfProbe?.let { it.overlayCompositions++ }
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val mapPalette = remember(lp) { lp.mapCartographicPalette() }
    val look = LocalLinkpointLook.current
    val headerFocusRequester = remember { FocusRequester() }
    NonModalPanelFocusEffect(
        panelFocusRequester = headerFocusRequester,
        restoreFocusRequester = restoreFocusRequester,
        focusKey = state.visible,
    )
    val currentSelfPosState by rememberUpdatedState(selfPosState)
    val currentCameraYawRadState by rememberUpdatedState(cameraYawRadState)
    val currentPanOffsetX by rememberUpdatedState(state.panOffsetX)
    val currentPanOffsetY by rememberUpdatedState(state.panOffsetY)
    val currentZoom by rememberUpdatedState(state.zoom)
    val currentRotateWithCamera by rememberUpdatedState(state.rotateWithCamera)
    val currentOnTapWalk by rememberUpdatedState(onTapWalk)
    val currentOnLongPressTeleport by rememberUpdatedState(onLongPressTeleport)
    val currentOnPan by rememberUpdatedState(onPan)
    val parcelGeometry = remember(parcelOverlay.revision) {
        MiniMapNavigation.buildParcelGeometry(parcelOverlay)
    }
    val quantizedSelfZState = remember(selfPosState) {
        derivedStateOf { selfPosState.value.z.roundToInt() }
    }
    val quantizedSelfPosState = remember(selfPosState) {
        derivedStateOf {
            val pos = selfPosState.value
            QuantizedSelfPos(
                x = pos.x.roundToInt(),
                y = pos.y.roundToInt(),
                z = pos.z.roundToInt(),
            )
        }
    }
    val pipsState = remember(
        nearbyAvatars,
        selfId,
        friendIds,
        mutedIds,
        contactSetState,
        avatarMarkColors,
        quantizedSelfZState,
    ) {
        derivedStateOf {
            MiniMapNavigation.buildAvatarPips(
                nearby = nearbyAvatars,
                selfId = selfId,
                selfZ = quantizedSelfZState.value.toFloat(),
                friendIds = friendIds,
                mutedIds = mutedIds,
                contactSetState = contactSetState,
                avatarMarkColors = avatarMarkColors,
            )
        }
    }
    val currentPipsState by rememberUpdatedState(pipsState)
    val hitRadiusPx = with(LocalDensity.current) { 24.dp.toPx() }
    val currentHitRadiusPx by rememberUpdatedState(hitRadiusPx)
    var selectedPipId by remember { mutableStateOf<UUID?>(null) }

    val backdropUrl = remember(region?.handle, region?.gridX, region?.gridY, mapServerUrl) {
        if (region != null && region.handle != 0L) {
            MapTiles.tileUrl(region.gridX, region.gridY, mapServerUrl)
        } else {
            null
        }
    }

    val fontScale = LocalDensity.current.fontScale
    val overlayWidthDp = if (compact) HUD_MINIMAP_COMPACT_WIDTH else HUD_MINIMAP_STANDARD_WIDTH
    val widthModifier = Modifier.width(overlayWidthDp)
    val radarCanvasSize = canvasSizeOverride ?: if (compact) HUD_MINIMAP_COMPACT_CANVAS else HUD_MINIMAP_STANDARD_CANVAS

    val miniMapLabel = stringResource(R.string.world_tools_minimap)
    val panNorthLabel = stringResource(R.string.world_map_pan_north_cd)
    val panSouthLabel = stringResource(R.string.world_map_pan_south_cd)
    val panEastLabel = stringResource(R.string.world_map_pan_east_cd)
    val panWestLabel = stringResource(R.string.world_map_pan_west_cd)
    val maskedResidentName = stringResource(R.string.world_minimap_masked_resident_name)
    val stepPan: (stepRight: Float, stepUp: Float) -> Unit = { stepRight, stepUp ->
        val (nextX, nextY) = MiniMapNavigation.applyStepPan(
            selfPos = currentSelfPosState.value,
            currentPanOffsetX = currentPanOffsetX,
            currentPanOffsetY = currentPanOffsetY,
            stepRight = stepRight,
            stepUp = stepUp,
            zoom = currentZoom,
            rotateWithCamera = currentRotateWithCamera,
            cameraYawRad = currentCameraYawRadState.value,
        )
        currentOnPan(nextX, nextY)
    }
    val onPanNorth: () -> Unit = { stepPan(0f, 1f) }
    val onPanSouth: () -> Unit = { stepPan(0f, -1f) }
    val onPanEast: () -> Unit = { stepPan(1f, 0f) }
    val onPanWest: () -> Unit = { stepPan(-1f, 0f) }

    if (collapsedToPill) {
        val stackCollapsedHeader = shouldStackMinimapHeader(
            containerWidthDp = overlayWidthDp,
            fontScale = fontScale,
            buttonCount = 1,
            horizontalPaddingDp = 12.dp,
        )
        ThemedHudSurface(
            modifier = modifier
                .then(widthModifier)
                .defaultMinSize(minHeight = 48.dp)
                .semantics { paneTitle = miniMapLabel }
                .testTag("world_minimap_overlay"),
            accentColor = cs.primary,
            showTopStrip = true,
        ) {
            if (stackCollapsedHeader) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    MinimapCoordinateHeader(
                        selfPosState = selfPosState,
                        rlvaCanShowLocation = rlvaCanShowLocation,
                        headerFocusRequester = headerFocusRequester,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThemedIconButton(
                            onClick = onClose,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("minimap_close_button"),
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.world_minimap_close_cd), modifier = Modifier.size(18.dp))
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MinimapCoordinateHeader(
                        selfPosState = selfPosState,
                        rlvaCanShowLocation = rlvaCanShowLocation,
                        headerFocusRequester = headerFocusRequester,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    ThemedIconButton(
                        onClick = onClose,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("minimap_close_button"),
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.world_minimap_close_cd), modifier = Modifier.size(18.dp))
                    }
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

    val stackExpandedHeader = shouldStackMinimapHeader(
        containerWidthDp = overlayWidthDp,
        fontScale = fontScale,
        buttonCount = 2,
        horizontalPaddingDp = 16.dp,
    )

    val context = LocalContext.current
    val minimapLabels = MinimapAccessibility.localizedCanvasSemanticsLabels()
    val accessibilitySnapshotState = remember(context, quantizedSelfPosState, pipsState, rlvaCanShowLocation, state.zoom.label, state.rotateWithCamera, state.activeWaypoint) {
        derivedStateOf {
            val qPos = quantizedSelfPosState.value
            val quantizedVec = Vec3(qPos.x.toFloat(), qPos.y.toFloat(), qPos.z.toFloat())
            val pips = pipsState.value
            val nearestPip = MinimapAccessibility.findNearestPip(pips, quantizedVec)
            val friendCount = pips.count { it.relationship == MiniMapRelationshipKind.FRIEND }
            val blockedCount = pips.count { it.relationship == MiniMapRelationshipKind.BLOCKED }
            val description = MinimapAccessibility.formatContentDescription(
                selfPos = quantizedVec,
                rlvaCanShowLocation = rlvaCanShowLocation,
                pipCount = pips.size,
                zoomLabel = state.zoom.label,
                friendCount = friendCount,
                blockedCount = blockedCount,
            ).asString(context)
            val stateDescription = MinimapAccessibility.formatStateDescription(
                rotateWithCamera = state.rotateWithCamera,
                activeWaypoint = state.activeWaypoint,
                rlvaCanShowLocation = rlvaCanShowLocation,
                cameraUpLabel = context.getString(R.string.world_minimap_state_camera_up),
                northUpLabel = context.getString(R.string.world_minimap_state_north_up),
                formatWithWaypoint = { orientation, target ->
                    context.getString(R.string.world_minimap_state_with_waypoint, orientation, target)
                },
                formatWithWaypointActive = { orientation ->
                    context.getString(R.string.world_minimap_state_with_waypoint_active, orientation)
                },
            )
            MinimapAccessibilitySnapshot(
                nearestPip = nearestPip,
                description = description,
                stateDescription = stateDescription,
            )
        }
    }

    ThemedHudSurface(
        modifier = modifier
            .then(widthModifier)
            .semantics { paneTitle = miniMapLabel }
            .testTag("world_minimap_overlay"),
        accentColor = cs.primary,
        showTopStrip = true,
    ) {
        Box {
            Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MinimapExpandedHeader(
                    stackExpandedHeader = stackExpandedHeader,
                    state = state,
                    selfPosState = selfPosState,
                    rlvaCanShowLocation = rlvaCanShowLocation,
                    headerFocusRequester = headerFocusRequester,
                    onToggleChatRings = onToggleChatRings,
                    onToggleWhisperRing = onToggleWhisperRing,
                    onToggleChatRing = onToggleChatRing,
                    onToggleShoutRing = onToggleShoutRing,
                    onToggleAutoCenter = onToggleAutoCenter,
                    onRecenter = onRecenter,
                    onPanNorth = onPanNorth,
                    onPanSouth = onPanSouth,
                    onPanEast = onPanEast,
                    onPanWest = onPanWest,
                    onStopTracking = onStopTracking,
                    hasMarkedAvatars = avatarMarkColors.isNotEmpty(),
                    onClearAllAvatarMarkColors = onClearAllAvatarMarkColors,
                    onToggleShowObjects = onToggleShowObjects,
                    onToggleShowPropertyLines = onToggleShowPropertyLines,
                    onToggleShowParcelsForSale = onToggleShowParcelsForSale,
                    onOpenAboutLand = onOpenAboutLand,
                    onOpenWorldMap = onOpenWorldMap,
                    onClose = onClose,
                )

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
                                    val target = accessibilitySnapshotState.value.nearestPip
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
                                    val target = accessibilitySnapshotState.value.nearestPip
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
                                onPanNorth = onPanNorth,
                                onPanSouth = onPanSouth,
                                onPanEast = onPanEast,
                                onPanWest = onPanWest,
                            )
                        }
                        .semantics {
                            val snapshot = accessibilitySnapshotState.value
                            MinimapAccessibility.buildMinimapCanvasSemantics(
                                description = snapshot.description,
                                state = snapshot.stateDescription,
                                nearestPip = snapshot.nearestPip,
                                onWalkToCenter = { onTapWalk(MinimapAccessibility.REGION_CENTER_COORD, MinimapAccessibility.REGION_CENTER_COORD) },
                                onTeleportToCenter = { onLongPressTeleport(MinimapAccessibility.REGION_CENTER_COORD, MinimapAccessibility.REGION_CENTER_COORD) },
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
                                labels = minimapLabels,
                                maskedResidentName = maskedResidentName,
                                panNorthLabel = panNorthLabel,
                                panSouthLabel = panSouthLabel,
                                panEastLabel = panEastLabel,
                                panWestLabel = panWestLabel,
                                onPanNorth = onPanNorth,
                                onPanSouth = onPanSouth,
                                onPanEast = onPanEast,
                                onPanWest = onPanWest,
                            ).invoke(this)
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
                                        selfPos = currentSelfPosState.value,
                                        currentPanOffsetX = dragPanX,
                                        currentPanOffsetY = dragPanY,
                                        dragDeltaPxX = dragAmount.x,
                                        dragDeltaPxY = dragAmount.y,
                                        canvasWidthPx = size.width.toFloat(),
                                        canvasHeightPx = size.height.toFloat(),
                                        zoom = currentZoom,
                                        rotateWithCamera = currentRotateWithCamera,
                                        cameraYawRad = currentCameraYawRadState.value,
                                    )
                                    dragPanX = nextX
                                    dragPanY = nextY
                                    currentOnPan(nextX, nextY)
                                },
                            )
                        }
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onTap = { offset ->
                                    val liveSelfPos = currentSelfPosState.value
                                    val liveCameraYawRad = currentCameraYawRadState.value
                                    val (cx, cy) = MiniMapNavigation.viewportCenter(
                                        selfPos = liveSelfPos,
                                        panOffsetX = currentPanOffsetX,
                                        panOffsetY = currentPanOffsetY,
                                    )
                                    val hit = MiniMapNavigation.hitTestPip(
                                        pips = currentPipsState.value,
                                        tapX = offset.x,
                                        tapY = offset.y,
                                        canvasWidth = size.width.toFloat(),
                                        canvasHeight = size.height.toFloat(),
                                        centerX = cx,
                                        centerY = cy,
                                        zoom = currentZoom,
                                        rotateWithCamera = currentRotateWithCamera,
                                        cameraYawRad = liveCameraYawRad,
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
                                            centerX = cx,
                                            centerY = cy,
                                            zoom = currentZoom,
                                            rotateWithCamera = currentRotateWithCamera,
                                            cameraYawRad = liveCameraYawRad,
                                        )
                                        currentOnTapWalk(rx, ry)
                                    }
                                },
                                onLongPress = { offset ->
                                    selectedPipId = null
                                    val liveSelfPos = currentSelfPosState.value
                                    val liveCameraYawRad = currentCameraYawRadState.value
                                    val (cx, cy) = MiniMapNavigation.viewportCenter(
                                        selfPos = liveSelfPos,
                                        panOffsetX = currentPanOffsetX,
                                        panOffsetY = currentPanOffsetY,
                                    )
                                    val u = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                    val v = (offset.y / size.height.toFloat()).coerceIn(0f, 1f)
                                    val (rx, ry) = MiniMapNavigation.normalizedTapToRegionCoord(
                                        u = u,
                                        v = v,
                                        centerX = cx,
                                        centerY = cy,
                                        zoom = currentZoom,
                                        rotateWithCamera = currentRotateWithCamera,
                                        cameraYawRad = liveCameraYawRad,
                                    )
                                    currentOnLongPressTeleport(rx, ry)
                                },
                            )
                        }
                        .testTag("minimap_canvas"),
                ) {
                    val backdropModifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val liveSelfPos = selfPosState.value
                            val (cx, cy) = MiniMapNavigation.viewportCenter(
                                selfPos = liveSelfPos,
                                panOffsetX = state.panOffsetX,
                                panOffsetY = state.panOffsetY,
                            )
                            val backdropTransform = MiniMapNavigation.computeBackdropTransform(
                                centerX = cx,
                                centerY = cy,
                                zoom = state.zoom,
                                rotateWithCamera = state.rotateWithCamera,
                                cameraYawRad = cameraYawRadState.value,
                            )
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
                    if (parcelOverlaySnapshot != null && parcelOverlaySnapshot.hasData && (showLandOwners || showPropertyLines)) {
                        val parcelOverlayCache = remember { MinimapParcelOverlayCache() }
                        val zoomScale = MiniMapNavigation.REGION_SIZE_METERS / state.zoom.spanMeters
                        Box(
                            modifier = backdropModifier
                                .testTag("minimap_parcel_overlay")
                                .drawWithCache {
                                    val widthPx = size.width.roundToInt()
                                    val heightPx = size.height.roundToInt()
                                    val cachedBitmap = parcelOverlayCache.getOrRender(
                                        snapshot = parcelOverlaySnapshot,
                                        showLandOwners = showLandOwners,
                                        showPropertyLines = showPropertyLines,
                                        zoomScale = zoomScale,
                                        widthPx = widthPx,
                                        heightPx = heightPx,
                                        density = this,
                                        layoutDirection = layoutDirection,
                                        onGridRender = { perfProbe?.let { it.parcelGridRenders++ } },
                                    )
                                    onDrawBehind {
                                        perfProbe?.let { it.parcelOverlayDraws++ }
                                        if (cachedBitmap != null && widthPx > 0 && heightPx > 0) {
                                            drawImage(
                                                image = cachedBitmap,
                                                dstSize = IntSize(widthPx, heightPx),
                                            )
                                        }
                                    }
                                },
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(mapPalette.overlayScrim.copy(alpha = MINIMAP_OVERLAY_SCRIM_ALPHA)),
                    )

                    val haloColor = cs.background
                    val friendColor = lp.ok
                    val blockedColor = cs.outlineVariant
                    val residentColor = cs.secondary
                    val radarColors = remember(cs, lp, mapPalette) {
                        resolveMinimapRadarContrastColors(
                            colorScheme = cs,
                            extra = lp,
                            mapPalette = mapPalette,
                        )
                    }
                    val forSaleFillColor = lp.warn.copy(alpha = 0.34f)
                    val auctionFillColor = cs.tertiary.copy(alpha = 0.34f)
                    val trackingColor = lp.warn
                    val shoutDashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(6f, 4f), 0f) }
                    val whisperDashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(3f, 3f), 0f) }
                    val shoutHaloStroke = remember(shoutDashEffect) { Stroke(width = 3.25f, pathEffect = shoutDashEffect) }
                    val shoutStroke = remember(shoutDashEffect) { Stroke(width = 1.25f, pathEffect = shoutDashEffect) }
                    val chatHaloStroke = remember { Stroke(width = 3.4f) }
                    val chatStroke = remember { Stroke(width = 1.4f) }
                    val whisperHaloStroke = remember(whisperDashEffect) { Stroke(width = 3.25f, pathEffect = whisperDashEffect) }
                    val whisperStroke = remember(whisperDashEffect) { Stroke(width = 1.25f, pathEffect = whisperDashEffect) }
                    val scratchForSaleQuadPath = remember { Path() }
                    val scratchConePath = remember { Path() }
                    val scratchPipHaloPath = remember { Path() }
                    val scratchPipFillPath = remember { Path() }
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        perfProbe?.let { it.radarCanvasDraws++ }
                        val w = size.width
                        val h = size.height
                        val liveSelfPos = selfPosState.value
                        val liveCameraYawRad = cameraYawRadState.value
                        val (viewCenterX, viewCenterY) = MiniMapNavigation.viewportCenter(
                            selfPos = liveSelfPos,
                            panOffsetX = state.panOffsetX,
                            panOffsetY = state.panOffsetY,
                        )
                        val pips = pipsState.value
                        val selectedId = selectedPipId
                        val (selfU, selfV) = MiniMapNavigation.projectToNormalized(
                            worldX = liveSelfPos.x,
                            worldY = liveSelfPos.y,
                            centerX = viewCenterX,
                            centerY = viewCenterY,
                            zoom = state.zoom,
                            rotateWithCamera = state.rotateWithCamera,
                            cameraYawRad = liveCameraYawRad,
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
                                    liveCameraYawRad,
                                )
                                val (u2, v2) = MiniMapNavigation.projectToNormalized(
                                    cell.eastX,
                                    cell.southY,
                                    viewCenterX,
                                    viewCenterY,
                                    state.zoom,
                                    state.rotateWithCamera,
                                    liveCameraYawRad,
                                )
                                val (u3, v3) = MiniMapNavigation.projectToNormalized(
                                    cell.eastX,
                                    cell.northY,
                                    viewCenterX,
                                    viewCenterY,
                                    state.zoom,
                                    state.rotateWithCamera,
                                    liveCameraYawRad,
                                )
                                val (u4, v4) = MiniMapNavigation.projectToNormalized(
                                    cell.westX,
                                    cell.northY,
                                    viewCenterX,
                                    viewCenterY,
                                    state.zoom,
                                    state.rotateWithCamera,
                                    liveCameraYawRad,
                                )
                                val minU = minOf(u1, u2, u3, u4)
                                val maxU = maxOf(u1, u2, u3, u4)
                                val minV = minOf(v1, v2, v3, v4)
                                val maxV = maxOf(v1, v2, v3, v4)
                                if (maxU < 0f || minU > 1f || maxV < 0f || minV > 1f) continue
                                scratchForSaleQuadPath.reset()
                                scratchForSaleQuadPath.moveTo(u1 * w, v1 * h)
                                scratchForSaleQuadPath.lineTo(u2 * w, v2 * h)
                                scratchForSaleQuadPath.lineTo(u3 * w, v3 * h)
                                scratchForSaleQuadPath.lineTo(u4 * w, v4 * h)
                                scratchForSaleQuadPath.close()
                                drawPath(scratchForSaleQuadPath, color = if (cell.isAuction) auctionFillColor else forSaleFillColor)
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
                                    liveCameraYawRad,
                                )
                                val (u2, v2) = MiniMapNavigation.projectToNormalized(
                                    seg.x2,
                                    seg.y2,
                                    viewCenterX,
                                    viewCenterY,
                                    state.zoom,
                                    state.rotateWithCamera,
                                    liveCameraYawRad,
                                )
                                if ((u1 < -0.1f && u2 < -0.1f) || (u1 > 1.1f && u2 > 1.1f) ||
                                    (v1 < -0.1f && v2 < -0.1f) || (v1 > 1.1f && v2 > 1.1f)
                                ) {
                                    continue
                                }
                                val segStart = Offset(u1 * w, v1 * h)
                                val segEnd = Offset(u2 * w, v2 * h)
                                drawLine(
                                    color = radarColors.propertyLineHalo,
                                    start = segStart,
                                    end = segEnd,
                                    strokeWidth = 3.4f,
                                )
                                drawLine(
                                    color = radarColors.propertyLineColor,
                                    start = segStart,
                                    end = segEnd,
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
                                    cameraYawRad = liveCameraYawRad,
                                )
                                if (ou !in 0.02f..0.98f || ov !in 0.02f..0.98f) continue
                                val dotCenter = Offset(ou * w, ov * h)
                                drawCircle(color = radarColors.objectDotHalo, radius = 3.0f, center = dotCenter)
                                drawCircle(color = radarColors.objectDotColor, radius = 1.8f, center = dotCenter)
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
                                        color = radarColors.shoutRingHalo,
                                        radius = shoutPx,
                                        center = selfPt,
                                        style = shoutHaloStroke,
                                    )
                                    drawCircle(
                                        color = radarColors.shoutRingColor,
                                        radius = shoutPx,
                                        center = selfPt,
                                        style = shoutStroke,
                                    )
                                }
                            }
                            if (state.showChatRing) {
                                val chatPx = MiniMapNavigation.metersToPixels(chatRanges.sayMeters, canvasSpanPx, state.zoom)
                                if (chatPx > 1f) {
                                    drawCircle(
                                        color = radarColors.chatRingHalo,
                                        radius = chatPx,
                                        center = selfPt,
                                        style = chatHaloStroke,
                                    )
                                    drawCircle(
                                        color = radarColors.chatRingColor,
                                        radius = chatPx,
                                        center = selfPt,
                                        style = chatStroke,
                                    )
                                }
                            }
                            if (state.showWhisperRing) {
                                val whisperPx = MiniMapNavigation.metersToPixels(chatRanges.whisperMeters, canvasSpanPx, state.zoom)
                                if (whisperPx > 1f) {
                                    drawCircle(
                                        color = radarColors.whisperRingHalo,
                                        radius = whisperPx,
                                        center = selfPt,
                                        style = whisperHaloStroke,
                                    )
                                    drawCircle(
                                        color = radarColors.whisperRingColor,
                                        radius = whisperPx,
                                        center = selfPt,
                                        style = whisperStroke,
                                    )
                                }
                            }
                        }

                        // Camera FOV cone centered on projected user avatar
                        val coneAngle = if (state.rotateWithCamera) {
                            -PI.toFloat() * 0.5f
                        } else {
                            -liveCameraYawRad
                        }
                        val coneLen = w * 0.34f
                        val halfFov = 0.42f
                        scratchConePath.reset()
                        scratchConePath.moveTo(selfPt.x, selfPt.y)
                        scratchConePath.lineTo(selfPt.x + cos(coneAngle - halfFov) * coneLen, selfPt.y + sin(coneAngle - halfFov) * coneLen)
                        scratchConePath.lineTo(selfPt.x + cos(coneAngle + halfFov) * coneLen, selfPt.y + sin(coneAngle + halfFov) * coneLen)
                        scratchConePath.close()
                        drawPath(scratchConePath, color = cs.primary.copy(alpha = 0.22f))

                        // Active Waypoint Beacon
                        state.activeWaypoint?.let { wp ->
                            val (wu, wv) = MiniMapNavigation.projectToNormalized(
                                worldX = wp.x,
                                worldY = wp.y,
                                centerX = viewCenterX,
                                centerY = viewCenterY,
                                zoom = state.zoom,
                                rotateWithCamera = state.rotateWithCamera,
                                cameraYawRad = liveCameraYawRad,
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
                                cameraYawRad = liveCameraYawRad,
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
                        drawMiniMapAvatarPips(
                            pips = pips,
                            selectedId = selectedId,
                            viewCenterX = viewCenterX,
                            viewCenterY = viewCenterY,
                            zoom = state.zoom,
                            rotateWithCamera = state.rotateWithCamera,
                            cameraYawRad = liveCameraYawRad,
                            friendColor = friendColor,
                            blockedColor = blockedColor,
                            residentColor = residentColor,
                            haloColor = haloColor,
                            scratchPipHaloPath = scratchPipHaloPath,
                            scratchPipFillPath = scratchPipFillPath,
                        )

                        // Self dot at projected user avatar position
                        if (selfU in -0.05f..1.05f && selfV in -0.05f..1.05f) {
                            drawCircle(haloColor, radius = 6.5f, center = selfPt)
                            drawCircle(cs.primary, radius = 5f, center = selfPt)
                            drawCircle(cs.onPrimary, radius = 2f, center = selfPt)
                        }
                    }
                }

                MinimapBottomControls(
                    state = state,
                    onRecenter = onRecenter,
                    onCycleZoom = onCycleZoom,
                    onToggleRotate = onToggleRotate,
                )

                Text(
                    text = stringResource(R.string.world_world_minimap_tap_walk_hold_tp),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
            }

            val activeSelectedPipId = selectedPipId
            if (activeSelectedPipId != null) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .padding(6.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    MinimapSelectedPipCallout(
                        selectedPipId = activeSelectedPipId,
                        pipsState = pipsState,
                        selfPosState = selfPosState,
                        trackedAvatarId = state.trackedAvatarId,
                        rlvaCanShowNames = rlvaCanShowNames,
                        rlvaCanShowLocation = rlvaCanShowLocation,
                        onTapWalk = onTapWalk,
                        onLongPressTeleport = onLongPressTeleport,
                        onTeleportToAvatar = onTeleportToAvatar,
                        onFocusAvatar = onFocusAvatar,
                        onOpenProfile = onOpenProfile,
                        onStartIm = onStartIm,
                        onStartTracking = onStartTracking,
                        onStopTracking = onStopTracking,
                        avatarMarkColors = avatarMarkColors,
                        onSetAvatarMarkColor = onSetAvatarMarkColor,
                        onClearAvatarMarkColor = onClearAvatarMarkColor,
                        onDismiss = { selectedPipId = null },
                    )
                }
            }
        }
    }
}

@Composable
private fun MinimapExpandedHeader(
    stackExpandedHeader: Boolean,
    state: MiniMapState,
    selfPosState: State<Vec3>,
    rlvaCanShowLocation: Boolean,
    headerFocusRequester: FocusRequester,
    onToggleChatRings: (Boolean) -> Unit,
    onToggleWhisperRing: (Boolean) -> Unit,
    onToggleChatRing: (Boolean) -> Unit,
    onToggleShoutRing: (Boolean) -> Unit,
    onToggleAutoCenter: (Boolean) -> Unit,
    onRecenter: () -> Unit,
    onPanNorth: () -> Unit,
    onPanSouth: () -> Unit,
    onPanEast: () -> Unit,
    onPanWest: () -> Unit,
    onStopTracking: () -> Unit,
    hasMarkedAvatars: Boolean,
    onClearAllAvatarMarkColors: () -> Unit,
    onToggleShowObjects: (Boolean) -> Unit,
    onToggleShowPropertyLines: (Boolean) -> Unit,
    onToggleShowParcelsForSale: (Boolean) -> Unit,
    onOpenAboutLand: () -> Unit,
    onOpenWorldMap: () -> Unit,
    onClose: () -> Unit,
) {
    val actions: @Composable () -> Unit = {
        MinimapOverflowMenuButton(
            state = state,
            onToggleChatRings = onToggleChatRings,
            onToggleWhisperRing = onToggleWhisperRing,
            onToggleChatRing = onToggleChatRing,
            onToggleShoutRing = onToggleShoutRing,
            onToggleAutoCenter = onToggleAutoCenter,
            onRecenter = onRecenter,
            onPanNorth = onPanNorth,
            onPanSouth = onPanSouth,
            onPanEast = onPanEast,
            onPanWest = onPanWest,
            onStopTracking = onStopTracking,
            hasMarkedAvatars = hasMarkedAvatars,
            onClearAllAvatarMarkColors = onClearAllAvatarMarkColors,
            onToggleShowObjects = onToggleShowObjects,
            onToggleShowPropertyLines = onToggleShowPropertyLines,
            onToggleShowParcelsForSale = onToggleShowParcelsForSale,
            onOpenAboutLand = onOpenAboutLand,
            onOpenWorldMap = onOpenWorldMap,
        )
        ThemedIconButton(
            onClick = onClose,
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("minimap_close_button"),
        ) {
            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.world_minimap_close_cd), modifier = Modifier.size(18.dp))
        }
    }
    if (stackExpandedHeader) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            MinimapCoordinateHeader(
                selfPosState = selfPosState,
                rlvaCanShowLocation = rlvaCanShowLocation,
                headerFocusRequester = headerFocusRequester,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                actions()
            }
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MinimapCoordinateHeader(
                selfPosState = selfPosState,
                rlvaCanShowLocation = rlvaCanShowLocation,
                headerFocusRequester = headerFocusRequester,
                modifier = Modifier.weight(1f),
            )
            actions()
        }
    }
}

@Composable
private fun MinimapCoordinateHeader(
    selfPosState: State<Vec3>,
    rlvaCanShowLocation: Boolean,
    headerFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    LocalMinimapPerfProbe.current?.let { it.headerCompositions++ }
    val miniMapLabel = stringResource(R.string.world_tools_minimap)
    val headerText by remember(selfPosState, rlvaCanShowLocation, miniMapLabel) {
        derivedStateOf {
            if (rlvaCanShowLocation) {
                val pos = selfPosState.value
                "${pos.x.roundToInt()}, ${pos.y.roundToInt()}"
            } else {
                miniMapLabel
            }
        }
    }
    Text(
        text = headerText,
        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .linkpointFocusableHeader(headerFocusRequester)
            .testTag("minimap_coords_label"),
    )
}

@Composable
private fun MinimapOverflowMenuButton(
    state: MiniMapState,
    onToggleChatRings: (Boolean) -> Unit,
    onToggleWhisperRing: (Boolean) -> Unit,
    onToggleChatRing: (Boolean) -> Unit,
    onToggleShoutRing: (Boolean) -> Unit,
    onToggleAutoCenter: (Boolean) -> Unit,
    onRecenter: () -> Unit,
    onPanNorth: () -> Unit,
    onPanSouth: () -> Unit,
    onPanEast: () -> Unit,
    onPanWest: () -> Unit,
    onStopTracking: () -> Unit,
    hasMarkedAvatars: Boolean,
    onClearAllAvatarMarkColors: () -> Unit,
    onToggleShowObjects: (Boolean) -> Unit,
    onToggleShowPropertyLines: (Boolean) -> Unit,
    onToggleShowParcelsForSale: (Boolean) -> Unit,
    onOpenAboutLand: () -> Unit,
    onOpenWorldMap: () -> Unit,
) {
    LocalMinimapPerfProbe.current?.let { it.menuCompositions++ }
    var menuExpanded by remember { mutableStateOf(false) }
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
        ThemedDropdownMenu(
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
                selected = state.showChatRings,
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
                selected = state.showWhisperRing,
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
                selected = state.showChatRing,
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
                selected = state.showShoutRing,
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
                selected = state.autoCenter,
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
            ThemedDropdownMenuItem(
                text = { Text(stringResource(R.string.world_minimap_clear_all_marks)) },
                enabled = hasMarkedAvatars,
                leadingIcon = {
                    Icon(Icons.Filled.Palette, contentDescription = null, modifier = Modifier.size(18.dp))
                },
                onClick = {
                    menuExpanded = false
                    onClearAllAvatarMarkColors()
                },
                modifier = Modifier.testTag("minimap_menu_clear_all_marks"),
            )
            HorizontalDivider()
            ThemedDropdownMenuItem(
                text = { Text(stringResource(R.string.world_minimap_show_objects)) },
                leadingIcon = {
                    if (state.showObjects) {
                        Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                },
                selected = state.showObjects,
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
                selected = state.showPropertyLines,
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
                selected = state.showParcelsForSale,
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
            HorizontalDivider()
            ThemedDropdownMenuItem(
                text = { Text(stringResource(R.string.world_map_pan_north_cd)) },
                leadingIcon = {
                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = null, modifier = Modifier.size(18.dp))
                },
                onClick = onPanNorth,
                modifier = Modifier.testTag("minimap_menu_pan_north"),
            )
            ThemedDropdownMenuItem(
                text = { Text(stringResource(R.string.world_map_pan_south_cd)) },
                leadingIcon = {
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(18.dp))
                },
                onClick = onPanSouth,
                modifier = Modifier.testTag("minimap_menu_pan_south"),
            )
            ThemedDropdownMenuItem(
                text = { Text(stringResource(R.string.world_map_pan_east_cd)) },
                leadingIcon = {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, modifier = Modifier.size(18.dp))
                },
                onClick = onPanEast,
                modifier = Modifier.testTag("minimap_menu_pan_east"),
            )
            ThemedDropdownMenuItem(
                text = { Text(stringResource(R.string.world_map_pan_west_cd)) },
                leadingIcon = {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null, modifier = Modifier.size(18.dp))
                },
                onClick = onPanWest,
                modifier = Modifier.testTag("minimap_menu_pan_west"),
            )
        }
    }
}

@Composable
private fun MinimapBottomControls(
    state: MiniMapState,
    onRecenter: () -> Unit,
    onCycleZoom: () -> Unit,
    onToggleRotate: () -> Unit,
) {
    LocalMinimapPerfProbe.current?.let { it.bottomChipsCompositions++ }
    val cs = MaterialTheme.colorScheme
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
            label = if (state.rotateWithCamera) {
                stringResource(R.string.world_minimap_rotate_cam_short)
            } else {
                stringResource(R.string.world_minimap_north_up_short)
            },
            icon = Icons.Filled.Explore,
            checked = !state.rotateWithCamera,
            stateDescription = if (state.rotateWithCamera) {
                stringResource(R.string.world_minimap_rotate_with_camera)
            } else {
                stringResource(R.string.world_minimap_north_up)
            },
            accent = cs.primary,
            onClick = onToggleRotate,
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("minimap_rotate_button"),
        )
    }
}

@Composable
private fun MinimapSelectedPipCallout(
    selectedPipId: UUID,
    pipsState: State<List<MiniMapAvatarPip>>,
    selfPosState: State<Vec3>,
    trackedAvatarId: UUID?,
    rlvaCanShowNames: Boolean,
    rlvaCanShowLocation: Boolean,
    onTapWalk: (x: Float, y: Float) -> Unit,
    onLongPressTeleport: (x: Float, y: Float) -> Unit,
    onTeleportToAvatar: ((MiniMapAvatarPip) -> Unit)?,
    onFocusAvatar: (MiniMapAvatarPip) -> Unit,
    onOpenProfile: (MiniMapAvatarPip) -> Unit,
    onStartIm: (MiniMapAvatarPip) -> Unit,
    onStartTracking: (MiniMapAvatarPip) -> Unit,
    onStopTracking: () -> Unit,
    avatarMarkColors: Map<UUID, MiniMapMarkColor>,
    onSetAvatarMarkColor: (UUID, MiniMapMarkColor) -> Unit,
    onClearAvatarMarkColor: (UUID) -> Unit,
    onDismiss: () -> Unit,
) {
    val selectedPip by remember(selectedPipId, pipsState) {
        derivedStateOf { pipsState.value.firstOrNull { it.id == selectedPipId } }
    }
    val pip = selectedPip ?: return
    val distMeters by remember(pip.x, pip.y, selfPosState) {
        derivedStateOf {
            val pos = selfPosState.value
            hypot((pip.x - pos.x).toDouble(), (pip.y - pos.y).toDouble()).roundToInt()
        }
    }
    val quantizedSelfZ by remember(selfPosState) {
        derivedStateOf { selfPosState.value.z.roundToInt().toFloat() }
    }
    val isTracked = trackedAvatarId == pip.id
    MinimapResidentCalloutPill(
        pip = pip,
        distanceMeters = distMeters,
        selfPosZ = quantizedSelfZ,
        rlvaCanShowNames = rlvaCanShowNames,
        rlvaCanShowLocation = rlvaCanShowLocation,
        isTracked = isTracked,
        activeMarkColor = avatarMarkColors[pip.id],
        onWalk = {
            onTapWalk(pip.x, pip.y)
            onDismiss()
        },
        onTeleport = {
            if (onTeleportToAvatar != null) {
                onTeleportToAvatar(pip)
            } else {
                onLongPressTeleport(pip.x, pip.y)
            }
            onDismiss()
        },
        onFocusAvatar = {
            onFocusAvatar(pip)
            onDismiss()
        },
        onOpenProfile = {
            onOpenProfile(pip)
            onDismiss()
        },
        onStartIm = {
            onStartIm(pip)
            onDismiss()
        },
        onToggleTracking = {
            if (isTracked) {
                onStopTracking()
            } else {
                onStartTracking(pip)
            }
            onDismiss()
        },
        onSetMarkColor = { color -> onSetAvatarMarkColor(pip.id, color) },
        onClearMarkColor = { onClearAvatarMarkColor(pip.id) },
        onDismiss = onDismiss,
    )
}

private fun resolveMiniMapPipColor(
    pip: MiniMapAvatarPip,
    friendColor: Color,
    blockedColor: Color,
    residentColor: Color,
    haloColor: Color,
): Color {
    if (pip.relationship == MiniMapRelationshipKind.BLOCKED) return blockedColor
    val customArgb = pip.customColorArgb
    if (customArgb != null) {
        return contrastSafeContactColor(
            colorArgb = customArgb,
            surface = haloColor,
            minRatio = ColorContrast.WCAG_AA_CHROME,
        )
    }
    return when (pip.relationship) {
        MiniMapRelationshipKind.FRIEND -> friendColor
        MiniMapRelationshipKind.BLOCKED -> blockedColor
        MiniMapRelationshipKind.RESIDENT -> residentColor
    }
}

/** Resolved high-contrast foreground and halo pairs for the five [WorldMinimapOverlay] radar layers. */
internal data class MinimapRadarContrastColors(
    val propertyLineColor: Color,
    val propertyLineHalo: Color,
    val objectDotColor: Color,
    val objectDotHalo: Color,
    val shoutRingColor: Color,
    val shoutRingHalo: Color,
    val chatRingColor: Color,
    val chatRingHalo: Color,
    val whisperRingColor: Color,
    val whisperRingHalo: Color,
)

/**
 * Resolves opaque foregrounds and contrasting dual-layer halos for [WorldMinimapOverlay]
 * property lines, object dots, and whisper/chat/shout range rings so every layer maintains
 * >= 3.0:1 non-text contrast over both pure black and pure white terrain across all palettes.
 */
internal fun resolveMinimapRadarContrastColors(
    colorScheme: ColorScheme,
    extra: LinkpointColors,
    mapPalette: MapCartographicPalette,
): MinimapRadarContrastColors {
    fun haloFor(foreground: Color): Color = ColorContrast.bestOnColor(
        container = foreground,
        preferred = mapPalette.overlayScrim,
        alternate = mapPalette.overlayInk,
        minRatio = ColorContrast.WCAG_AA_CHROME,
    )

    val propertyLineColor = colorScheme.onSurface.copy(alpha = 1f)
    val objectDotColor = colorScheme.onSurfaceVariant.copy(alpha = 1f)
    val shoutRingColor = colorScheme.tertiary.copy(alpha = 1f)
    val chatRingColor = colorScheme.primary.copy(alpha = 1f)
    val whisperRingColor = extra.ok.copy(alpha = 1f)

    return MinimapRadarContrastColors(
        propertyLineColor = propertyLineColor,
        propertyLineHalo = haloFor(propertyLineColor),
        objectDotColor = objectDotColor,
        objectDotHalo = haloFor(objectDotColor),
        shoutRingColor = shoutRingColor,
        shoutRingHalo = haloFor(shoutRingColor),
        chatRingColor = chatRingColor,
        chatRingHalo = haloFor(chatRingColor),
        whisperRingColor = whisperRingColor,
        whisperRingHalo = haloFor(whisperRingColor),
    )
}

private fun DrawScope.drawMiniMapAvatarPips(
    pips: List<MiniMapAvatarPip>,
    selectedId: UUID?,
    viewCenterX: Float,
    viewCenterY: Float,
    zoom: app.linkpoint.core.scene.MiniMapZoom,
    rotateWithCamera: Boolean,
    cameraYawRad: Float,
    friendColor: Color,
    blockedColor: Color,
    residentColor: Color,
    haloColor: Color,
    scratchPipHaloPath: Path,
    scratchPipFillPath: Path,
) {
    val w = size.width
    val h = size.height
    for (pip in pips) {
        val (u, v) = MiniMapNavigation.projectToNormalized(
            worldX = pip.x,
            worldY = pip.y,
            centerX = viewCenterX,
            centerY = viewCenterY,
            zoom = zoom,
            rotateWithCamera = rotateWithCamera,
            cameraYawRad = cameraYawRad,
        )
        if (u !in 0.04f..0.96f || v !in 0.04f..0.96f) continue
        val pt = Offset(u * w, v * h)
        val pipColor = resolveMiniMapPipColor(
            pip = pip,
            friendColor = friendColor,
            blockedColor = blockedColor,
            residentColor = residentColor,
            haloColor = haloColor,
        )
        if (selectedId == pip.id) {
            drawCircle(color = haloColor.copy(alpha = 0.72f), radius = 11f, center = pt)
            drawCircle(color = pipColor, radius = 11f, center = pt, style = Stroke(width = 2.2f))
        }

        when (pip.relationship) {
            MiniMapRelationshipKind.FRIEND -> {
                scratchPipHaloPath.reset()
                scratchPipHaloPath.moveTo(pt.x, pt.y - 7.5f)
                scratchPipHaloPath.lineTo(pt.x + 7.5f, pt.y)
                scratchPipHaloPath.lineTo(pt.x, pt.y + 7.5f)
                scratchPipHaloPath.lineTo(pt.x - 7.5f, pt.y)
                scratchPipHaloPath.close()

                scratchPipFillPath.reset()
                scratchPipFillPath.moveTo(pt.x, pt.y - 5.5f)
                scratchPipFillPath.lineTo(pt.x + 5.5f, pt.y)
                scratchPipFillPath.lineTo(pt.x, pt.y + 5.5f)
                scratchPipFillPath.lineTo(pt.x - 5.5f, pt.y)
                scratchPipFillPath.close()

                drawPath(scratchPipHaloPath, color = haloColor)
                drawPath(scratchPipFillPath, color = pipColor)
                drawPath(scratchPipFillPath, color = haloColor, style = Stroke(width = 1f))
                drawPipAltitudeCaret(pt = pt, altitude = pip.altitude, color = pipColor, offsetPx = 8.5f)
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
                        drawCircle(pipColor, radius = 4f, center = pt)
                    }

                    AltitudeRelation.ABOVE -> {
                        scratchPipHaloPath.reset()
                        scratchPipHaloPath.moveTo(pt.x, pt.y - 6.8f)
                        scratchPipHaloPath.lineTo(pt.x - 6f, pt.y + 5.2f)
                        scratchPipHaloPath.lineTo(pt.x + 6f, pt.y + 5.2f)
                        scratchPipHaloPath.close()

                        scratchPipFillPath.reset()
                        scratchPipFillPath.moveTo(pt.x, pt.y - 5f)
                        scratchPipFillPath.lineTo(pt.x - 4.5f, pt.y + 4f)
                        scratchPipFillPath.lineTo(pt.x + 4.5f, pt.y + 4f)
                        scratchPipFillPath.close()

                        drawPath(scratchPipHaloPath, color = haloColor)
                        drawPath(scratchPipFillPath, color = pipColor)
                    }

                    AltitudeRelation.BELOW -> {
                        scratchPipHaloPath.reset()
                        scratchPipHaloPath.moveTo(pt.x, pt.y + 6.8f)
                        scratchPipHaloPath.lineTo(pt.x - 6f, pt.y - 5.2f)
                        scratchPipHaloPath.lineTo(pt.x + 6f, pt.y - 5.2f)
                        scratchPipHaloPath.close()

                        scratchPipFillPath.reset()
                        scratchPipFillPath.moveTo(pt.x, pt.y + 5f)
                        scratchPipFillPath.lineTo(pt.x - 4.5f, pt.y - 4f)
                        scratchPipFillPath.lineTo(pt.x + 4.5f, pt.y - 4f)
                        scratchPipFillPath.close()

                        drawPath(scratchPipHaloPath, color = haloColor)
                        drawPath(scratchPipFillPath, color = pipColor)
                    }
                }
            }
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
    activeMarkColor: MiniMapMarkColor?,
    onWalk: () -> Unit,
    onTeleport: () -> Unit,
    onFocusAvatar: () -> Unit,
    onOpenProfile: () -> Unit,
    onStartIm: () -> Unit,
    onToggleTracking: () -> Unit,
    onSetMarkColor: (MiniMapMarkColor) -> Unit,
    onClearMarkColor: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val look = LocalLinkpointLook.current
    var markPickerExpanded by remember(pip.id) { mutableStateOf(false) }
    val displayName = MinimapAccessibility.displayNameForPip(
        pip,
        rlvaCanShowNames,
        maskedName = stringResource(R.string.world_minimap_masked_resident_name),
    )
    val badgeLabel = MinimapAccessibility.relationshipLabel(
        pip.relationship,
        friendLabel = stringResource(R.string.world_minimap_relationship_friend),
        blockedLabel = stringResource(R.string.world_minimap_relationship_blocked),
        residentLabel = stringResource(R.string.world_minimap_resident_fallback),
    )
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
    val markLabel = stringResource(R.string.world_minimap_mark)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("minimap_resident_callout"),
        shape = look.tileShape,
        color = cs.surfaceContainerHigh.copy(alpha = 0.90f),
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 6.dp),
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
                ThemedHudChip(
                    label = markLabel,
                    icon = Icons.Filled.Palette,
                    active = markPickerExpanded || activeMarkColor != null,
                    checked = markPickerExpanded,
                    onClick = { markPickerExpanded = !markPickerExpanded },
                    accent = cs.primary,
                    accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                        markLabel,
                        displayName,
                        "resident",
                    ),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("minimap_callout_mark_button"),
                )
            }
            if (markPickerExpanded) {
                AvatarMarkColorPickerStrip(
                    selectedColor = activeMarkColor,
                    onSelectColor = onSetMarkColor,
                    onClearColor = onClearMarkColor,
                    testTagPrefix = "minimap_mark",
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
    val snapshot = AutoPilotAnnouncementHelper.snapshotForWaypoint(
        waypoint,
        autoPilotState,
        autoPilotAnnouncementLabels(),
    )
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
        else -> stringResource(R.string.world_minimap_autopilot_active)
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
            Icon(Icons.Filled.Navigation, contentDescription = stringResource(R.string.world_minimap_autopilot_waypoint_cd), modifier = Modifier.size(16.dp))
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
                Icon(Icons.Filled.Stop, contentDescription = stringResource(R.string.world_minimap_stop_autopilot_cd), modifier = Modifier.size(18.dp))
            }
        }
    }
}
