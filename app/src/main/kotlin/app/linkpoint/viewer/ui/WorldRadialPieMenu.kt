package app.linkpoint.viewer.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.WorldBeacon
import app.linkpoint.core.scene.WorldPicker
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedClickableSurface
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointFocusable
import app.linkpoint.viewer.ui.components.rememberHapticPerformer
import app.linkpoint.viewer.ui.components.rememberModalTransitionAudioController
import app.linkpoint.viewer.ui.components.rememberReducedMotionEnabled
import app.linkpoint.viewer.ui.components.rememberUiAudioPerformer
import java.util.UUID
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** Active presentation mode for a picked in-world object or avatar in [WorldScreen]. */
internal enum class WorldPickPresentation {
    RADIAL_PIE,
    ACTION_SHEET,
}

internal fun resolveWorldPickPresentation(radialPieMenuEnabled: Boolean): WorldPickPresentation = if (radialPieMenuEnabled) WorldPickPresentation.RADIAL_PIE else WorldPickPresentation.ACTION_SHEET

/** Canonical 8-slice clockwise radial pie menu actions, starting at top (-90 deg). */
enum class RadialPieAction {
    TOUCH,
    PAY,
    PROFILE,
    MUTE,
    INSPECT,
    TRACK,
    TAKE,
    SIT,
}

/** Minimum safe margin from all viewport edges when anchoring [WorldRadialPieMenu]. */
internal const val RADIAL_PIE_VIEWPORT_MARGIN_DP = 115f

internal const val RADIAL_PIE_SLICE_COUNT = 8
internal const val RADIAL_PIE_SLICE_SWEEP_DEG = 45f
internal const val RADIAL_PIE_START_OFFSET_DEG = -112.5f

private val RADIAL_PIE_OUTER_RADIUS_DP = 108.dp
private val RADIAL_PIE_INNER_RADIUS_DP = 46.dp
private val RADIAL_PIE_RING_DIAMETER_DP = 216.dp
private val RADIAL_PIE_HUB_DIAMETER_DP = 90.dp
private val RADIAL_PIE_SLICE_TARGET_DP = 52.dp
private val RADIAL_PIE_MORE_PILL_GAP_DP = 14.dp
private val RADIAL_PIE_MORE_PILL_HEIGHT_DP = 48.dp
private val RADIAL_PIE_EDGE_PAD_DP = 8.dp
private const val RADIAL_PIE_MIN_RING_DIAMETER_DP = 160f

/**
 * Resolved responsive geometry for [WorldRadialPieMenu], scaled proportionally with
 * [LocalDensity.current.fontScale] and clamped to safe viewport bounds.
 */
internal data class RadialPieGeometry(
    val scaleFactor: Float,
    val outerRadiusDp: Dp,
    val innerRadiusDp: Dp,
    val ringDiameterDp: Dp,
    val hubDiameterDp: Dp,
    val sliceTargetDp: Dp,
    val viewportMarginDp: Float,
)

/**
 * Computes responsive radial pie menu dimensions for [viewportWidthDp] x [viewportHeightDp]
 * at the given [fontScale]. Scales radii, hub diameter, and slice targets proportionally with
 * font scale while clamping the outer ring inside safe viewport bounds with room for the
 * "More Actions" pill.
 */
internal fun computeRadialPieGeometry(
    viewportWidthDp: Float,
    viewportHeightDp: Float,
    fontScale: Float,
): RadialPieGeometry {
    val baseDiameter = RADIAL_PIE_RING_DIAMETER_DP.value
    val requestedScale = fontScale.coerceIn(1.0f, 2.0f)
    val maxDiameterByWidth = (viewportWidthDp - RADIAL_PIE_EDGE_PAD_DP.value * 2f)
        .coerceAtLeast(RADIAL_PIE_MIN_RING_DIAMETER_DP)
    val verticalPillAllowance = RADIAL_PIE_MORE_PILL_GAP_DP.value +
        RADIAL_PIE_MORE_PILL_HEIGHT_DP.value * requestedScale
    val maxDiameterByHeight = (viewportHeightDp - RADIAL_PIE_EDGE_PAD_DP.value * 2f - verticalPillAllowance)
        .coerceAtLeast(RADIAL_PIE_MIN_RING_DIAMETER_DP)
    val maxRingDiameter = minOf(maxDiameterByWidth, maxDiameterByHeight)
    val effectiveScale = ((baseDiameter * requestedScale).coerceAtMost(maxRingDiameter) / baseDiameter)
        .coerceAtLeast(RADIAL_PIE_MIN_RING_DIAMETER_DP / baseDiameter)
    val outerRadius = RADIAL_PIE_OUTER_RADIUS_DP.value * effectiveScale
    val innerRadius = RADIAL_PIE_INNER_RADIUS_DP.value * effectiveScale
    val ringDiameter = outerRadius * 2f
    val hubDiameter = (RADIAL_PIE_HUB_DIAMETER_DP.value * effectiveScale).coerceAtLeast(48f)
    val sliceTarget = (RADIAL_PIE_SLICE_TARGET_DP.value * effectiveScale).coerceAtLeast(48f)
    val marginDp = outerRadius + (RADIAL_PIE_VIEWPORT_MARGIN_DP - RADIAL_PIE_OUTER_RADIUS_DP.value)
    return RadialPieGeometry(
        scaleFactor = effectiveScale,
        outerRadiusDp = outerRadius.dp,
        innerRadiusDp = innerRadius.dp,
        ringDiameterDp = ringDiameter.dp,
        hubDiameterDp = hubDiameter.dp,
        sliceTargetDp = sliceTarget.dp,
        viewportMarginDp = marginDp,
    )
}

/**
 * Centers a pill of width [pillWidthPx] around [centerXPx] while clamping it inside
 * `[edgePadPx, viewportWidthPx - pillWidthPx - edgePadPx]`.
 */
internal fun computeClampedPillLeftPx(
    centerXPx: Float,
    pillWidthPx: Float,
    viewportWidthPx: Float,
    edgePadPx: Float,
    safeLeftPx: Float = 0f,
    safeRightPx: Float = 0f,
): Float {
    val safePillWidth = pillWidthPx.coerceAtLeast(0f)
    val minLeft = safeLeftPx.coerceAtLeast(0f) + edgePadPx
    val maxLeft = (viewportWidthPx - safeRightPx.coerceAtLeast(0f) - safePillWidth - edgePadPx).coerceAtLeast(minLeft)
    return (centerXPx - safePillWidth * 0.5f).coerceIn(minLeft, maxLeft)
}

/** Result of hit-testing a point relative to the center of the radial pie ring. */
internal sealed interface RadialPieHitResult {
    data class Slice(val index: Int, val action: RadialPieAction) : RadialPieHitResult

    data object CenterCancel : RadialPieHitResult

    data object Outside : RadialPieHitResult
}

/** Resolved display and gating state for a single radial pie menu wedge. */
internal data class RadialPieSliceState(
    val action: RadialPieAction,
    val label: String,
    val enabled: Boolean,
    val stateDescription: String? = null,
)

/**
 * Clamp the radial menu anchor to keep the entire ring within safe viewport bounds using [marginPx]
 * on all edges. When [tapXPx] or [tapYPx] is null/non-finite (e.g. Mouselook reticle pick),
 * defaults to the viewport center.
 */
internal fun computeRadialMenuAnchor(
    tapXPx: Float?,
    tapYPx: Float?,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    marginPx: Float,
    safeLeftPx: Float = 0f,
    safeTopPx: Float = 0f,
    safeRightPx: Float = 0f,
    safeBottomPx: Float = 0f,
): Pair<Float, Float> {
    val safeW = viewportWidthPx.coerceAtLeast(0f)
    val safeH = viewportHeightPx.coerceAtLeast(0f)
    val safeMargin = marginPx.coerceAtLeast(0f)
    val leftInset = safeLeftPx.coerceAtLeast(0f)
    val topInset = safeTopPx.coerceAtLeast(0f)
    val rightInset = safeRightPx.coerceAtLeast(0f)
    val bottomInset = safeBottomPx.coerceAtLeast(0f)
    val minX = leftInset + safeMargin
    val maxX = safeW - rightInset - safeMargin
    val minY = topInset + safeMargin
    val maxY = safeH - bottomInset - safeMargin
    val safeCenterX = leftInset + (safeW - leftInset - rightInset).coerceAtLeast(0f) * 0.5f
    val safeCenterY = topInset + (safeH - topInset - bottomInset).coerceAtLeast(0f) * 0.5f
    val rawX = tapXPx?.takeIf { it.isFinite() } ?: safeCenterX
    val rawY = tapYPx?.takeIf { it.isFinite() } ?: safeCenterY
    val clampedX = if (maxX <= minX) {
        safeCenterX
    } else {
        rawX.coerceIn(minX, maxX)
    }
    val clampedY = if (maxY <= minY) {
        safeCenterY
    } else {
        rawY.coerceIn(minY, maxY)
    }
    return clampedX to clampedY
}

/**
 * Hit-test a point `([dx], [dy])` relative to the radial pie center against the annular ring
 * defined by `[innerRadiusPx, outerRadiusPx]`.
 *
 * Wedge 0 ([RadialPieAction.TOUCH]) spans `-112.5°` to `-67.5°` (centered at top `-90°`),
 * proceeding clockwise in 45° increments.
 */
internal fun hitTestRadialPie(
    dx: Float,
    dy: Float,
    innerRadiusPx: Float,
    outerRadiusPx: Float,
): RadialPieHitResult {
    if (!dx.isFinite() || !dy.isFinite()) return RadialPieHitResult.Outside
    val dist = hypot(dx, dy)
    if (dist <= innerRadiusPx) return RadialPieHitResult.CenterCancel
    if (dist > outerRadiusPx) return RadialPieHitResult.Outside
    val angleDeg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
    val shifted = ((angleDeg - RADIAL_PIE_START_OFFSET_DEG) % 360f + 360f) % 360f
    val index = (shifted / RADIAL_PIE_SLICE_SWEEP_DEG).toInt().coerceIn(0, RADIAL_PIE_SLICE_COUNT - 1)
    return RadialPieHitResult.Slice(index = index, action = RadialPieAction.entries[index])
}

/**
 * Resolve the 8 canonical radial pie slices in fixed clockwise angular order, disabling
 * inapplicable or RLVa-blocked slices without removing wedges so muscle memory is preserved.
 */
internal fun resolveRadialPieSlices(
    isAvatar: Boolean,
    hasTargetId: Boolean,
    isSelfAvatar: Boolean,
    hasOwnerProfileId: Boolean,
    canPerformWorldInventoryActions: Boolean,
    isMuted: Boolean,
    touchBlockedByRlva: Boolean,
    sitBlockedByRlva: Boolean,
    touchLabel: String = "TOUCH",
    payLabel: String = "PAY",
    profileLabel: String = "PROFILE",
    muteLabel: String = if (isMuted) "UNMUTE" else "MUTE",
    inspectLabel: String = "INSPECT",
    trackLabel: String = "TRACK",
    takeLabel: String = "TAKE",
    sitLabel: String = "SIT",
    unavailableState: String = "Unavailable",
    rlvaBlockedState: String = "Blocked by RLVa",
    touchRlvaBlockedState: String = rlvaBlockedState,
    sitRlvaBlockedState: String = rlvaBlockedState,
): List<RadialPieSliceState> {
    val touchEnabled = !isAvatar && !touchBlockedByRlva
    val touchState = when {
        isAvatar -> unavailableState
        touchBlockedByRlva -> touchRlvaBlockedState
        else -> null
    }
    val payEnabled = hasTargetId && (!isAvatar || !isSelfAvatar)
    val payState = if (payEnabled) null else unavailableState
    val profileEnabled = if (isAvatar) hasTargetId else hasOwnerProfileId
    val profileState = if (profileEnabled) null else unavailableState
    val muteEnabled = hasTargetId && (!isAvatar || !isSelfAvatar)
    val muteState = if (muteEnabled) null else unavailableState
    val takeEnabled = !isAvatar && canPerformWorldInventoryActions
    val takeState = if (takeEnabled) null else unavailableState
    val sitEnabled = !isAvatar && hasTargetId && !sitBlockedByRlva
    val sitState = when {
        isAvatar || !hasTargetId -> unavailableState
        sitBlockedByRlva -> sitRlvaBlockedState
        else -> null
    }

    return listOf(
        RadialPieSliceState(RadialPieAction.TOUCH, touchLabel, touchEnabled, touchState),
        RadialPieSliceState(RadialPieAction.PAY, payLabel, payEnabled, payState),
        RadialPieSliceState(RadialPieAction.PROFILE, profileLabel, profileEnabled, profileState),
        RadialPieSliceState(RadialPieAction.MUTE, muteLabel, muteEnabled, muteState),
        RadialPieSliceState(RadialPieAction.INSPECT, inspectLabel, enabled = true),
        RadialPieSliceState(RadialPieAction.TRACK, trackLabel, enabled = true),
        RadialPieSliceState(RadialPieAction.TAKE, takeLabel, takeEnabled, takeState),
        RadialPieSliceState(RadialPieAction.SIT, sitLabel, sitEnabled, sitState),
    )
}

/**
 * Step keyboard selection clockwise ([delta] > 0) or counter-clockwise ([delta] < 0),
 * preferring the next enabled slice while wrapping cleanly around the 8-slice ring.
 */
internal fun nextRadialSliceIndex(
    currentIndex: Int,
    delta: Int,
    slices: List<RadialPieSliceState>,
): Int {
    if (slices.isEmpty()) return 0
    val count = slices.size
    val step = if (delta >= 0) 1 else -1
    var candidate = ((currentIndex % count) + count) % count
    for (i in 0 until count) {
        candidate = (candidate + step + count) % count
        if (slices[candidate].enabled) return candidate
    }
    return ((currentIndex + step) % count + count) % count
}

/**
 * Anchored 8-slice radial pie menu overlay shown on in-world object/avatar picks when
 * `Prefs.radialPieMenuEnabled` is true. Dispatches the 8 canonical actions through existing
 * [ViewerHost] and session handlers with RLVa guards intact, and escalates to [WorldActionSheet]
 * via `More Actions` or `INSPECT`.
 */
@Composable
fun WorldRadialPieMenu(
    host: ViewerHost,
    hit: PickHit,
    onOpenMoreActions: () -> Unit,
    onOpenProfile: (UUID, String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val session = host.session
    val sessionState by session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val propsMap by session.objectProperties.collectAsState()
    val knownNames by session.knownNames.collectAsState()
    val mutedIds by session.mutedIds.collectAsState()
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by session.rlvaRestrictions.collectAsState()
    val quantizedAgentPos by rememberRlvaReachAgentPosition(session.agentPosition)
    val performHaptic = rememberHapticPerformer()
    val performUiAudio = rememberUiAudioPerformer()

    val obj = hit.obj
    val targetId = hit.fullId ?: obj.fullId
    val hideNames = remember(rlvaEnabled, rlvaRestrictions) {
        rlvaEnabled && !session.rlva.canShowNames()
    }
    val touchReach = remember(rlvaEnabled, rlvaRestrictions, quantizedAgentPos, obj.localId, hit.worldPoint) {
        session.queryRlvaTouchReach(
            localId = obj.localId,
            position = hit.worldPoint,
            rlvaEnabled = rlvaEnabled,
        )
    }
    val touchBlockedByRlva = touchReach.blockedByRlva
    val sitReach = remember(rlvaEnabled, rlvaRestrictions, quantizedAgentPos, targetId) {
        session.queryRlvaSitReach(
            targetId = targetId,
            rlvaEnabled = rlvaEnabled,
        )
    }
    val sitBlockedByRlva = sitReach.blockedByRlva

    val props = if (!hit.isAvatar) {
        (targetId?.let { propsMap[it] }) ?: session.objectPropertiesFor(obj.localId, targetId)
    } else {
        null
    }
    val rawOwnerId = props?.ownerId ?: obj.ownerId
    val resolvedOwnerId = rawOwnerId?.takeUnless { it.mostSignificantBits == 0L && it.leastSignificantBits == 0L }
    val attachRoot = if (!hit.isAvatar) session.scene.attachmentRoot(obj) else null
    val worldActionRoot = if (!hit.isAvatar && attachRoot == null) {
        session.scene.root(obj)?.takeUnless { it.isAvatar } ?: obj
    } else {
        obj
    }
    val canPerformWorldInventoryActions = canPerformWorldObjectInventoryActions(obj, attachRoot)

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
    LaunchedEffect(resolvedOwnerId, isConnected) {
        if (!isConnected || resolvedOwnerId == null) return@LaunchedEffect
        val _ = runConnectedSessionAction(session) {
            session.requestAgentName(resolvedOwnerId)
        }
    }

    val displayName = if (hit.isAvatar) {
        if (hideNames) {
            stringResource(R.string.world_minimap_resident_fallback)
        } else {
            targetId?.let { knownNames[it] }?.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.world_radial_resident_fallback_id, obj.localId)
        }
    } else {
        resolveObjectDisplayName(obj, props, knownNames)
    }
    val ownerName = resolveObjectOwnerName(obj, props, knownNames)
    val isMuted = targetId != null && targetId in mutedIds
    val isSelfAvatar = hit.isAvatar && targetId != null && targetId == session.selfId

    val slices = resolveRadialPieSlices(
        isAvatar = hit.isAvatar,
        hasTargetId = targetId != null,
        isSelfAvatar = isSelfAvatar,
        hasOwnerProfileId = resolvedOwnerId != null,
        canPerformWorldInventoryActions = canPerformWorldInventoryActions,
        isMuted = isMuted,
        touchBlockedByRlva = touchBlockedByRlva,
        sitBlockedByRlva = sitBlockedByRlva,
        touchLabel = stringResource(R.string.world_radial_pie_slice_touch),
        payLabel = stringResource(R.string.world_radial_pie_slice_pay),
        profileLabel = stringResource(R.string.world_radial_pie_slice_profile),
        muteLabel = stringResource(
            if (isMuted) R.string.world_radial_pie_slice_unmute else R.string.world_radial_pie_slice_mute,
        ),
        inspectLabel = stringResource(R.string.world_radial_pie_slice_inspect),
        trackLabel = stringResource(R.string.world_radial_pie_slice_track),
        takeLabel = stringResource(R.string.world_radial_pie_slice_take),
        sitLabel = stringResource(R.string.world_radial_pie_slice_sit),
        unavailableState = stringResource(R.string.world_radial_pie_state_unavailable),
        rlvaBlockedState = stringResource(R.string.world_radial_pie_state_rlva_blocked),
        touchRlvaBlockedState = rlvaTouchBlockedNotice(touchReach.maxDistanceMeters).let { notice ->
            notice.maxDistanceMeters?.let { limit ->
                stringResource(notice.resId, LocaleFormatters.formatMeters(limit))
            } ?: stringResource(notice.resId)
        },
        sitRlvaBlockedState = rlvaSitBlockedNotice(sitReach.maxDistanceMeters).let { notice ->
            notice.maxDistanceMeters?.let { limit ->
                stringResource(notice.resId, LocaleFormatters.formatMeters(limit))
            } ?: stringResource(notice.resId)
        },
    )

    WorldRadialPieMenuContent(
        targetName = displayName,
        anchorXPx = hit.screenX,
        anchorYPx = hit.screenY,
        slices = slices,
        onSelectAction = { action ->
            performHaptic(HapticEffect.VIEWPORT_PICK)
            performUiAudio(UiInteractionSound.BUTTON_TAP)
            when (action) {
                RadialPieAction.TOUCH -> {
                    if (!hit.isAvatar && !touchBlockedByRlva) {
                        val _ = runConnectedSessionAction(session) {
                            session.touchObject(
                                obj.localId,
                                hit.faceIndex,
                                hit.worldPoint,
                                hit.uv,
                                hit.st,
                                hit.normal,
                                hit.binormal,
                            )
                        }
                    }
                    onDismiss()
                }

                RadialPieAction.PAY -> {
                    if (targetId != null) {
                        if (hit.isAvatar) {
                            if (!isSelfAvatar) {
                                host.openPaymentModal(PaymentTarget.Resident(targetId, displayName))
                            }
                        } else {
                            host.openPaymentModal(
                                PaymentTarget.InWorldObject(
                                    id = targetId,
                                    name = displayName,
                                    localId = obj.localId,
                                    ownerId = resolvedOwnerId ?: obj.ownerId,
                                ),
                            )
                        }
                    }
                    onDismiss()
                }

                RadialPieAction.PROFILE -> {
                    if (hit.isAvatar && targetId != null) {
                        onOpenProfile(targetId, displayName)
                    } else if (!hit.isAvatar && resolvedOwnerId != null) {
                        val profileName = ownerName.takeIf { it != "—" } ?: displayName
                        onOpenProfile(resolvedOwnerId, profileName)
                    }
                    onDismiss()
                }

                RadialPieAction.MUTE -> {
                    if (targetId != null && (!hit.isAvatar || !isSelfAvatar)) {
                        val _ = runConnectedSessionAction(session) {
                            if (isMuted) {
                                session.unmuteEntity(targetId, displayName)
                            } else {
                                session.muteEntity(targetId, displayName, isObject = !hit.isAvatar)
                            }
                        }
                    }
                    onDismiss()
                }

                RadialPieAction.INSPECT -> {
                    onOpenMoreActions()
                }

                RadialPieAction.TRACK -> {
                    host.setActiveBeacon(WorldBeacon(displayName, hit.worldPoint, obj.localId))
                    onDismiss()
                }

                RadialPieAction.TAKE -> {
                    if (!hit.isAvatar && canPerformWorldInventoryActions) {
                        val _ = runConnectedSessionAction(session) {
                            session.takeObject(worldActionRoot.localId)
                        }
                    }
                    onDismiss()
                }

                RadialPieAction.SIT -> {
                    if (!hit.isAvatar && targetId != null && !sitBlockedByRlva) {
                        val _ = runConnectedSessionAction(session) {
                            val sitOffset = WorldPicker.localSitOffset(hit, session.scene)
                            val _ = session.sitOn(targetId, sitOffset)
                        }
                    }
                    onDismiss()
                }
            }
        },
        onMoreActions = {
            performHaptic(HapticEffect.VIEWPORT_PICK)
            onOpenMoreActions()
        },
        onDismiss = onDismiss,
        modifier = modifier,
    )
}

/**
 * Stateless, theme-aware Compose presentation for the anchored 8-slice radial pie menu.
 * Supports pointer tap hit-testing, hardware keyboard navigation, TalkBack focusable semantics,
 * safe 115.dp viewport clamping, and reduced motion.
 */
@Composable
internal fun WorldRadialPieMenuContent(
    targetName: String,
    anchorXPx: Float?,
    anchorYPx: Float?,
    slices: List<RadialPieSliceState>,
    onSelectAction: (RadialPieAction) -> Unit,
    onMoreActions: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    safeDrawingInsets: WindowInsets = WindowInsets.safeDrawing,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val safeLeftPx = safeDrawingInsets.getLeft(density, layoutDirection).toFloat()
    val safeTopPx = safeDrawingInsets.getTop(density).toFloat()
    val safeRightPx = safeDrawingInsets.getRight(density, layoutDirection).toFloat()
    val safeBottomPx = safeDrawingInsets.getBottom(density).toFloat()
    val reducedMotion = rememberReducedMotionEnabled()
    val containerFocusRequester = remember { FocusRequester() }
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val transitionAudio = rememberModalTransitionAudioController()
    val handleDismiss: () -> Unit = {
        transitionAudio.emitCloseOnce()
        currentOnDismiss()
    }

    val initialFocused = remember(slices) {
        slices.indexOfFirst { it.enabled }.coerceAtLeast(0)
    }
    var focusedIndex by remember(slices) { mutableIntStateOf(initialFocused) }
    var appeared by remember { mutableStateOf(reducedMotion) }

    LaunchedEffect(Unit) {
        appeared = true
        val _ = runCatching { containerFocusRequester.requestFocus() }
    }

    val scaleAnim by animateFloatAsState(
        targetValue = if (appeared) 1f else 0.88f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "radial_pie_scale",
    )
    val alphaAnim by animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "radial_pie_alpha",
    )
    val effectiveScale = if (reducedMotion) 1f else scaleAnim
    val effectiveAlpha = if (reducedMotion) 1f else alphaAnim

    val dismissScrimCd = stringResource(R.string.world_radial_pie_dismiss_scrim_cd)
    val menuCd = stringResource(R.string.world_radial_pie_menu_cd, targetName)
    val cancelLabel = stringResource(R.string.world_radial_pie_cancel)
    val cancelCd = stringResource(R.string.world_radial_pie_cancel_cd, targetName)
    val moreActionsLabel = stringResource(R.string.world_radial_pie_more_actions)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .focusRequester(containerFocusRequester)
            .linkpointFocusable()
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (event.key) {
                    Key.Escape -> {
                        handleDismiss()
                        true
                    }

                    Key.DirectionRight, Key.DirectionDown -> {
                        focusedIndex = nextRadialSliceIndex(focusedIndex, +1, slices)
                        true
                    }

                    Key.DirectionLeft, Key.DirectionUp -> {
                        focusedIndex = nextRadialSliceIndex(focusedIndex, -1, slices)
                        true
                    }

                    Key.Enter, Key.NumPadEnter, Key.Spacebar -> {
                        val activeSlice = slices.getOrNull(focusedIndex)
                        if (activeSlice != null && activeSlice.enabled) {
                            onSelectAction(activeSlice.action)
                        }
                        true
                    }

                    else -> false
                }
            }
            .testTag("world_radial_pie_menu"),
    ) {
        val viewportWidthPx = with(density) { maxWidth.toPx() }
        val viewportHeightPx = with(density) { maxHeight.toPx() }
        val geometry = computeRadialPieGeometry(
            viewportWidthDp = maxWidth.value,
            viewportHeightDp = maxHeight.value,
            fontScale = density.fontScale,
        )
        val marginPx = with(density) { geometry.viewportMarginDp.dp.toPx() }
        val (centerXPx, centerYPx) = computeRadialMenuAnchor(
            tapXPx = anchorXPx,
            tapYPx = anchorYPx,
            viewportWidthPx = viewportWidthPx,
            viewportHeightPx = viewportHeightPx,
            marginPx = marginPx,
            safeLeftPx = safeLeftPx,
            safeTopPx = safeTopPx,
            safeRightPx = safeRightPx,
            safeBottomPx = safeBottomPx,
        )

        val ringDiameterPx = with(density) { geometry.ringDiameterDp.toPx() }
        val outerRadiusPx = with(density) { geometry.outerRadiusDp.toPx() }
        val innerRadiusPx = with(density) { geometry.innerRadiusDp.toPx() }
        val midRadiusPx = (outerRadiusPx + innerRadiusPx) * 0.5f
        val sliceTargetPx = with(density) { geometry.sliceTargetDp.toPx() }
        val moreGapPx = with(density) { RADIAL_PIE_MORE_PILL_GAP_DP.toPx() }
        val edgePadPx = with(density) { RADIAL_PIE_EDGE_PAD_DP.toPx() }

        // Full-bleed dark neutral dimming scrim keeping the 3D scene crisp in both light and dark themes
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(lp.overlayScrim.copy(alpha = 0.45f * effectiveAlpha))
                .semantics {
                    contentDescription = dismissScrimCd
                    role = Role.Button
                }
                .audioClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    sound = null,
                    onClick = handleDismiss,
                )
                .testTag("world_radial_scrim"),
        )

        // Anchored 8-slice radial ring + center target hub
        val ringLeftPx = (centerXPx - ringDiameterPx * 0.5f).roundToInt()
        val ringTopPx = (centerYPx - ringDiameterPx * 0.5f).roundToInt()

        val activeSliceColor = cs.primaryContainer
        val activeSliceStroke = cs.onPrimaryContainer.copy(alpha = 0.28f)
        val activeSliceText = cs.onPrimaryContainer
        val inactiveSliceColor = cs.surfaceContainer.copy(alpha = 0.88f)
        val inactiveSliceStroke = cs.onSurface.copy(alpha = 0.16f)
        val inactiveSliceText = cs.onSurface
        val disabledSliceColor = cs.surfaceContainerLowest.copy(alpha = 0.55f)
        val disabledSliceStroke = cs.outlineVariant.copy(alpha = 0.20f)
        val disabledSliceText = cs.onSurfaceVariant.copy(alpha = 0.42f)

        Box(
            modifier = Modifier
                .offset { IntOffset(ringLeftPx, ringTopPx) }
                .size(geometry.ringDiameterDp)
                .scale(effectiveScale)
                .alpha(effectiveAlpha)
                .semantics { contentDescription = menuCd }
                .testTag("world_radial_ring"),
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(slices, innerRadiusPx, outerRadiusPx) {
                        detectTapGestures(
                            onPress = { offset ->
                                val dx = offset.x - size.width * 0.5f
                                val dy = offset.y - size.height * 0.5f
                                val hitResult = hitTestRadialPie(dx, dy, innerRadiusPx, outerRadiusPx)
                                if (hitResult is RadialPieHitResult.Slice) {
                                    val slice = slices.getOrNull(hitResult.index)
                                    if (slice != null && slice.enabled) {
                                        focusedIndex = hitResult.index
                                    }
                                }
                            },
                            onTap = { offset ->
                                val dx = offset.x - size.width * 0.5f
                                val dy = offset.y - size.height * 0.5f
                                when (val hitResult = hitTestRadialPie(dx, dy, innerRadiusPx, outerRadiusPx)) {
                                    is RadialPieHitResult.Slice -> {
                                        val slice = slices.getOrNull(hitResult.index)
                                        if (slice != null && slice.enabled) {
                                            focusedIndex = hitResult.index
                                            onSelectAction(slice.action)
                                        }
                                    }

                                    RadialPieHitResult.CenterCancel, RadialPieHitResult.Outside -> handleDismiss()
                                }
                            },
                        )
                    },
            ) {
                val cx = size.width * 0.5f
                val cy = size.height * 0.5f
                val outerRect = Rect(cx - outerRadiusPx, cy - outerRadiusPx, cx + outerRadiusPx, cy + outerRadiusPx)
                val innerRect = Rect(cx - innerRadiusPx, cy - innerRadiusPx, cx + innerRadiusPx, cy + innerRadiusPx)
                val strokeWidthPx = 1.dp.toPx()

                for (i in 0 until RADIAL_PIE_SLICE_COUNT) {
                    val slice = slices.getOrNull(i) ?: continue
                    val startAngle = RADIAL_PIE_START_OFFSET_DEG + i * RADIAL_PIE_SLICE_SWEEP_DEG
                    val isActive = slice.enabled && i == focusedIndex
                    val fillColor: Color
                    val borderColor: Color
                    when {
                        !slice.enabled -> {
                            fillColor = disabledSliceColor
                            borderColor = disabledSliceStroke
                        }

                        isActive -> {
                            fillColor = activeSliceColor
                            borderColor = activeSliceStroke
                        }

                        else -> {
                            fillColor = inactiveSliceColor
                            borderColor = inactiveSliceStroke
                        }
                    }

                    val wedgePath = Path().apply {
                        arcTo(
                            rect = outerRect,
                            startAngleDegrees = startAngle,
                            sweepAngleDegrees = RADIAL_PIE_SLICE_SWEEP_DEG,
                            forceMoveTo = true,
                        )
                        arcTo(
                            rect = innerRect,
                            startAngleDegrees = startAngle + RADIAL_PIE_SLICE_SWEEP_DEG,
                            sweepAngleDegrees = -RADIAL_PIE_SLICE_SWEEP_DEG,
                            forceMoveTo = false,
                        )
                        close()
                    }
                    drawPath(path = wedgePath, color = fillColor)
                    drawPath(path = wedgePath, color = borderColor, style = Stroke(width = strokeWidthPx))
                }
            }

            // Focusable accessible hit target + crisp label for each of the 8 slices
            for (i in 0 until RADIAL_PIE_SLICE_COUNT) {
                val slice = slices.getOrNull(i) ?: continue
                val midAngleRad = ((RADIAL_PIE_START_OFFSET_DEG + (i + 0.5f) * RADIAL_PIE_SLICE_SWEEP_DEG) * PI / 180.0)
                val labelCenterX = ringDiameterPx * 0.5f + (midRadiusPx * cos(midAngleRad)).toFloat()
                val labelCenterY = ringDiameterPx * 0.5f + (midRadiusPx * sin(midAngleRad)).toFloat()
                val isActive = slice.enabled && i == focusedIndex
                val labelColor = when {
                    !slice.enabled -> disabledSliceText
                    isActive -> activeSliceText
                    else -> inactiveSliceText
                }
                val sliceCd = if (slice.stateDescription != null) {
                    "${slice.label}, ${slice.stateDescription}"
                } else {
                    slice.label
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .offset {
                            IntOffset(
                                x = (labelCenterX - sliceTargetPx * 0.5f).roundToInt(),
                                y = (labelCenterY - sliceTargetPx * 0.5f).roundToInt(),
                            )
                        }
                        .size(geometry.sliceTargetDp)
                        .onFocusChanged { focusState ->
                            if (focusState.isFocused && slice.enabled) {
                                focusedIndex = i
                            }
                        }
                        .linkpointFocusable(shape = CircleShape)
                        .semantics(mergeDescendants = true) {
                            contentDescription = sliceCd
                            role = Role.Button
                            if (!slice.enabled) {
                                disabled()
                            }
                            slice.stateDescription?.let { stateDescription = it }
                        }
                        .audioClickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            enabled = slice.enabled,
                            onClickLabel = slice.label,
                            role = Role.Button,
                            sound = null,
                            onClick = {
                                focusedIndex = i
                                onSelectAction(slice.action)
                            },
                        )
                        .testTag("world_radial_slice_${slice.action.name.lowercase()}"),
                ) {
                    Text(
                        text = slice.label,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.4.sp,
                        ),
                        color = labelColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }

            // Center hub showing target icon, resolved target name, and CANCEL
            ThemedClickableSurface(
                onClick = handleDismiss,
                playInteractionSound = false,
                shape = LocalLinkpointLook.current.buttonShape,
                color = cs.surfaceContainer.copy(alpha = 0.94f),
                contentColor = cs.onSurface,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.7f)),
                shadowElevation = 6.dp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(geometry.hubDiameterDp)
                    .semantics(mergeDescendants = true) {
                        contentDescription = cancelCd
                        role = Role.Button
                    }
                    .testTag("world_radial_cancel_hub"),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.MyLocation,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = targetName,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = cs.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    Text(
                        text = cancelLabel,
                        style = MaterialTheme.typography.labelSmall.copy(
                            letterSpacing = 0.5.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }

        // Compact "More Actions" escalation pill directly below the radial ring (flips above if near bottom safe edge)
        val minMoreLeftPx = safeLeftPx + edgePadPx
        val minMoreTopPx = safeTopPx + edgePadPx
        val maxMoreRightPx = viewportWidthPx - safeRightPx - edgePadPx
        val maxMoreBottomPx = viewportHeightPx - safeBottomPx - edgePadPx
        val safeAvailableWidthDp = with(density) { (maxMoreRightPx - minMoreLeftPx).coerceAtLeast(0f).toDp() }

        ThemedClickableSurface(
            onClick = onMoreActions,
            shape = LocalLinkpointLook.current.buttonShape,
            color = cs.surfaceContainer.copy(alpha = 0.88f),
            contentColor = cs.onSurface,
            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
            shadowElevation = 6.dp,
            modifier = Modifier
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    val pillW = placeable.width.toFloat()
                    val pillH = placeable.height.toFloat()
                    val belowPillTopPx = centerYPx + outerRadiusPx + moreGapPx
                    val abovePillTopPx = centerYPx - outerRadiusPx - moreGapPx - pillH
                    val maxMoreTopPx = (maxMoreBottomPx - pillH).coerceAtLeast(minMoreTopPx)
                    val morePillTopPx = if (belowPillTopPx + pillH <= maxMoreBottomPx) {
                        belowPillTopPx.coerceIn(minMoreTopPx, maxMoreTopPx)
                    } else {
                        abovePillTopPx.coerceIn(minMoreTopPx, maxMoreTopPx)
                    }
                    val morePillLeftPx = computeClampedPillLeftPx(
                        centerXPx = centerXPx,
                        pillWidthPx = pillW,
                        viewportWidthPx = viewportWidthPx,
                        edgePadPx = edgePadPx,
                        safeLeftPx = safeLeftPx,
                        safeRightPx = safeRightPx,
                    )
                    layout(placeable.width, placeable.height) {
                        placeable.place(morePillLeftPx.roundToInt(), morePillTopPx.roundToInt())
                    }
                }
                .scale(effectiveScale)
                .alpha(effectiveAlpha)
                .widthIn(max = safeAvailableWidthDp)
                .defaultMinSize(
                    minWidth = minOf(160.dp, safeAvailableWidthDp),
                    minHeight = RADIAL_PIE_MORE_PILL_HEIGHT_DP,
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = moreActionsLabel
                    role = Role.Button
                }
                .testTag("world_radial_more_actions"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            ) {
                Text(
                    text = moreActionsLabel,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(
                    imageVector = Icons.Filled.ExpandMore,
                    contentDescription = null,
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
