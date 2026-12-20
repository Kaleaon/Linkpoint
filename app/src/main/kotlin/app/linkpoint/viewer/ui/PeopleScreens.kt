package app.linkpoint.viewer.ui

import androidx.annotation.StringRes
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AttachMoney
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkpoint.core.model.AutoPilotState
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.EstateAccessDeltaFlags
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.FriendRights
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.AreaSearchEngine
import app.linkpoint.core.scene.AreaSearchItem
import app.linkpoint.core.scene.AreaSearchQuery
import app.linkpoint.core.scene.AssetBlacklistType
import app.linkpoint.core.scene.CameraFocusTarget
import app.linkpoint.core.scene.MiniMapMarkColor
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WorldBeacon
import app.linkpoint.core.tools.Contact
import app.linkpoint.core.tools.ContactSet
import app.linkpoint.core.tools.ContactSetState
import app.linkpoint.core.tools.ContactSets
import app.linkpoint.core.tools.ResolvedContactSetInfo
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.SubViewEntry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LinkpointColors
import app.linkpoint.viewer.theme.LocalCrtEffectsEnabled
import app.linkpoint.viewer.theme.LocalDecorativeMotionAllowed
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import app.linkpoint.viewer.ui.components.AutoPilotAnnouncementHelper
import app.linkpoint.viewer.ui.components.AutoPilotAnnouncementTracker
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LinkpointInlineStatusBanner
import app.linkpoint.viewer.ui.components.LinkpointStateBlock
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.StatusBadgeTone
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedContentColumn
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSegmentedSubViewBar
import app.linkpoint.viewer.ui.components.ThemedStatusBadge
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.TransitionPoliteAnnouncer
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.audioCombinedClickable
import app.linkpoint.viewer.ui.components.autoPilotAnnouncementLabels
import app.linkpoint.viewer.ui.components.linkpointFocusable
import app.linkpoint.viewer.ui.components.rememberFrozenOrderList
import app.linkpoint.viewer.ui.components.rememberReducedMotionEnabled
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** True when [friend] is online, not the local resident, and has granted map location permission. */
internal fun canLocateFriendOnMap(friend: Friend, selfId: UUID?): Boolean = friend.id != selfId && friend.online == true && (friend.rightsHas and FriendRights.MAP) != 0

internal enum class FriendSortOrder(@param:StringRes val labelRes: Int) {
    STATUS(R.string.social_people_friends_sort_status),
    NAME_ASC(R.string.social_people_friends_sort_name_asc),
    NAME_DESC(R.string.social_people_friends_sort_name_desc),
}

internal fun filterAndSortFriends(
    friends: List<Friend>,
    activePeopleSubView: String,
    searchQuery: String,
    sortOrder: FriendSortOrder,
    activeSet: ContactSet? = null,
    contactSetState: ContactSetState = ContactSetState.EMPTY,
    locale: Locale = Locale.getDefault(),
): List<Friend> {
    val statusFiltered = when (activePeopleSubView) {
        "online" -> friends.filter { it.online == true }
        "offline" -> friends.filter { it.online != true }
        else -> friends
    }
    val setFiltered = if (activeSet == null) {
        statusFiltered
    } else {
        val members = activeSet.memberIds.toHashSet()
        statusFiltered.filter { ContactSets.normalizeUuid(it.id) in members }
    }
    val normalizedQuery = searchQuery.trim()
    val queryFiltered = if (normalizedQuery.isEmpty()) {
        setFiltered
    } else {
        setFiltered.filter { friend ->
            val alias = ContactSets.aliasFor(contactSetState, friend.id)
            (friend.name?.contains(normalizedQuery, ignoreCase = true) == true) ||
                (alias?.contains(normalizedQuery, ignoreCase = true) == true) ||
                friend.id.toString().contains(normalizedQuery, ignoreCase = true)
        }
    }
    fun sortName(friend: Friend): String {
        val alias = ContactSets.aliasFor(contactSetState, friend.id)?.trim()?.takeIf { it.isNotEmpty() }
        return alias ?: friend.name?.trim().orEmpty()
    }
    val effectiveSortOrder = if (sortOrder == FriendSortOrder.STATUS && activeSet != null && !activeSet.sortByOnline) {
        FriendSortOrder.NAME_ASC
    } else {
        sortOrder
    }
    val nameComparator = LocaleFormatters.nullableBlankLastComparator(
        locale = locale,
        descending = effectiveSortOrder == FriendSortOrder.NAME_DESC,
    )
    val comparator = when (effectiveSortOrder) {
        FriendSortOrder.STATUS -> compareByDescending<Friend> { it.online == true }
            .thenComparator { a, b -> nameComparator.compare(sortName(a), sortName(b)) }
            .thenBy { it.id.toString() }

        FriendSortOrder.NAME_ASC,
        FriendSortOrder.NAME_DESC,
        -> Comparator<Friend> { a, b ->
            nameComparator.compare(sortName(a), sortName(b))
        }.thenBy { it.id.toString() }
    }
    return queryFiltered.sortedWith(comparator)
}

internal enum class RadarMarkerKind {
    FRIEND,
    BLOCKED,
    RESIDENT,
}

internal enum class RadarDistanceBand {
    WHISPER,
    CHAT,
    SHOUT,
    OUT_OF_RANGE,
}

internal object RadarAccessibility {
    const val EMPTY_SUMMARY = "Region radar: 0 other avatars nearby"
    const val EMPTY_OBJECT_SUMMARY = "Region radar: 0 nearby objects detected"
    const val WHISPER_RANGE_METERS = 10f
    const val SAY_RANGE_METERS = 20f
    const val SHOUT_RANGE_METERS = 100f
    const val REGION_SIZE_METERS = 256f
    const val POLAR_RADIUS_FRACTION = 0.44f

    fun resolveMarkerKind(
        avatarId: UUID,
        friendIds: Set<UUID>,
        mutedIds: Set<UUID>,
    ): RadarMarkerKind = when {
        avatarId in mutedIds -> RadarMarkerKind.BLOCKED
        avatarId in friendIds -> RadarMarkerKind.FRIEND
        else -> RadarMarkerKind.RESIDENT
    }

    /**
     * In chat range only for a usable wire distance: a negative or
     * non-finite distance is unknown (see [classifyDistanceBand]'s
     * OUT_OF_RANGE), never "within 20 m" just because -5 <= 20.
     */
    fun isInChatRange(distanceMeters: Float): Boolean = distanceMeters.isFinite() && distanceMeters >= 0f &&
        distanceMeters <= SAY_RANGE_METERS

    /**
     * Rounded meters for a distance chip, or null (unknown) for a
     * negative/non-finite wire distance: "-5m" is a fabricated
     * measurement, while a genuine 0 still renders as 0.
     */
    fun displayRoundedMeters(distanceMeters: Float): Int? = if (distanceMeters.isFinite() && distanceMeters >= 0f) {
        saturatingRoundedMeters(distanceMeters)
    } else {
        null
    }

    fun classifyDistanceBand(distanceMeters: Float): RadarDistanceBand = when {
        !distanceMeters.isFinite() || distanceMeters < 0f -> RadarDistanceBand.OUT_OF_RANGE
        distanceMeters <= WHISPER_RANGE_METERS -> RadarDistanceBand.WHISPER
        distanceMeters <= SAY_RANGE_METERS -> RadarDistanceBand.CHAT
        distanceMeters <= SHOUT_RANGE_METERS -> RadarDistanceBand.SHOUT
        else -> RadarDistanceBand.OUT_OF_RANGE
    }

    private val COMPASS_DIRECTIONS = arrayOf(
        R.string.social_radar_compass_north,
        R.string.social_radar_compass_north_east,
        R.string.social_radar_compass_east,
        R.string.social_radar_compass_south_east,
        R.string.social_radar_compass_south,
        R.string.social_radar_compass_south_west,
        R.string.social_radar_compass_west,
        R.string.social_radar_compass_north_west,
    )

    /**
     * Round a meter value for display without ever throwing: Kotlin's
     * roundToInt throws on NaN and on magnitudes outside the Int range,
     * and radar distances come from the wire, where a corrupt or hostile
     * value (NaN position, 1e30 explicit distance) must not crash the
     * radar. NaN is unknown (null); infinities and overflow saturate to
     * the Int bounds; in-range values round exactly as roundToInt does.
     */
    fun saturatingRoundedMeters(meters: Double): Int? = when {
        meters.isNaN() -> null
        meters >= Int.MAX_VALUE.toDouble() -> Int.MAX_VALUE
        meters <= Int.MIN_VALUE.toDouble() -> Int.MIN_VALUE
        else -> meters.roundToInt()
    }

    fun saturatingRoundedMeters(meters: Float): Int? = saturatingRoundedMeters(meters.toDouble())

    /**
     * Maps Second Life horizontal offset ([dx] East, [dy] North) to an 8-point compass bearing.
     * 0° = North (+Y), 90° = East (+X), 180° = South (-Y), 270° = West (-X).
     * Null when the offset is non-finite or zero: no bearing is known
     * (a same-position target has no direction, never North).
     */
    fun compassBearing(dx: Double, dy: Double): Int? {
        // A non-finite offset has no bearing; atan2(NaN, ..) would
        // silently report North, inventing a direction.
        if (!dx.isFinite() || !dy.isFinite()) return null
        if (dx == 0.0 && dy == 0.0) return null
        val deg = Math.toDegrees(atan2(dx, dy))
        val normalized = ((deg % 360.0) + 360.0) % 360.0
        val sector = floor((normalized + 22.5) / 45.0).toInt() % 8
        return COMPASS_DIRECTIONS[sector]
    }

    /** Maximum pixel radius of the outer 100m polar scope ring on a canvas of [canvasWidth] × [canvasHeight]. */
    fun polarScopeMaxRadiusPx(canvasWidth: Float, canvasHeight: Float): Float = min(canvasWidth, canvasHeight).coerceAtLeast(1f) * POLAR_RADIUS_FRACTION

    /** Pixel radius for a concentric ring at [rangeMeters] under square-root polar scaling. */
    fun polarRingRadiusPx(
        rangeMeters: Float,
        canvasWidth: Float,
        canvasHeight: Float,
        maxRangeMeters: Float = SHOUT_RANGE_METERS,
    ): Float {
        val maxR = polarScopeMaxRadiusPx(canvasWidth, canvasHeight)
        val frac = (rangeMeters / maxRangeMeters.coerceAtLeast(1f)).coerceIn(0f, 1f)
        return sqrt(frac) * maxR
    }

    /**
     * Self-centered square-root polar projection matching canonical `RadarScope.jsx`.
     * Self is always plotted at the canvas center `(canvasWidth / 2, canvasHeight / 2)`,
     * expanding nearby whisper/chat targets and preventing edge clipping near region borders.
     */
    fun polarCoordsToCanvasOffset(
        targetX: Float,
        targetY: Float,
        selfX: Float,
        selfY: Float,
        canvasWidth: Float,
        canvasHeight: Float,
        maxRangeMeters: Float = SHOUT_RANGE_METERS,
    ): Offset {
        val cx = canvasWidth / 2f
        val cy = canvasHeight / 2f
        val dx = targetX - selfX
        val dy = targetY - selfY
        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (!dist.isFinite() || dist <= 1e-4f) return Offset(cx, cy)
        val r = polarRingRadiusPx(dist, canvasWidth, canvasHeight, maxRangeMeters)
        val ux = dx / dist
        val uy = dy / dist
        // +X East -> right (+canvasX), +Y North -> up (-canvasY)
        return Offset(cx + ux * r, cy - uy * r)
    }

    /** Inverse square-root polar mapping from a canvas tap ([tapX], [tapY]) to clamped region coordinates (0..256). */
    fun polarCanvasOffsetToRegionCoords(
        tapX: Float,
        tapY: Float,
        selfX: Float,
        selfY: Float,
        canvasWidth: Float,
        canvasHeight: Float,
        maxRangeMeters: Float = SHOUT_RANGE_METERS,
    ): Pair<Float, Float> {
        val cx = canvasWidth / 2f
        val cy = canvasHeight / 2f
        val vx = tapX - cx
        val vy = cy - tapY
        val rPx = hypot(vx.toDouble(), vy.toDouble()).toFloat()
        if (!rPx.isFinite() || rPx <= 1e-4f) {
            return selfX.coerceIn(0f, REGION_SIZE_METERS) to selfY.coerceIn(0f, REGION_SIZE_METERS)
        }
        val maxR = polarScopeMaxRadiusPx(canvasWidth, canvasHeight)
        val normR = (rPx / maxR).coerceIn(0f, 1f)
        val distMeters = normR * normR * maxRangeMeters
        val rx = (selfX + (vx / rPx) * distMeters).coerceIn(0f, REGION_SIZE_METERS)
        val ry = (selfY + (vy / rPx) * distMeters).coerceIn(0f, REGION_SIZE_METERS)
        return rx to ry
    }

    /** Find the nearest avatar dot within [hitRadiusPx] of a polar canvas tap, or null if none was hit. */
    fun hitTestAvatarOnCanvas(
        tapX: Float,
        tapY: Float,
        selfX: Float,
        selfY: Float,
        canvasWidth: Float,
        canvasHeight: Float,
        nearby: List<NearbyAvatar>,
        hitRadiusPx: Float,
    ): NearbyAvatar? {
        var best: NearbyAvatar? = null
        var bestDist = hitRadiusPx
        for (a in nearby) {
            val pos = polarCoordsToCanvasOffset(
                targetX = a.x.toFloat(),
                targetY = a.y.toFloat(),
                selfX = selfX,
                selfY = selfY,
                canvasWidth = canvasWidth,
                canvasHeight = canvasHeight,
            )
            val dist = hypot((pos.x - tapX).toDouble(), (pos.y - tapY).toDouble()).toFloat()
            if (dist <= bestDist) {
                bestDist = dist
                best = a
            }
        }
        return best
    }

    /** Find the nearest object blip within [hitRadiusPx] of a polar canvas tap, or null if none was hit. */
    fun hitTestObjectOnCanvas(
        tapX: Float,
        tapY: Float,
        selfX: Float,
        selfY: Float,
        canvasWidth: Float,
        canvasHeight: Float,
        nearbyObjects: List<AreaSearchItem>,
        hitRadiusPx: Float,
    ): AreaSearchItem? {
        var best: AreaSearchItem? = null
        var bestDist = hitRadiusPx
        for (obj in nearbyObjects) {
            val pos = polarCoordsToCanvasOffset(
                targetX = obj.worldPos.x,
                targetY = obj.worldPos.y,
                selfX = selfX,
                selfY = selfY,
                canvasWidth = canvasWidth,
                canvasHeight = canvasHeight,
            )
            val dist = hypot((pos.x - tapX).toDouble(), (pos.y - tapY).toDouble()).toFloat()
            if (dist <= bestDist) {
                bestDist = dist
                best = obj
            }
        }
        return best
    }

    fun summarizeRadarObjects(
        nearbyObjects: List<AreaSearchItem>,
        selfPosition: FloatArray?,
    ): UiText {
        if (nearbyObjects.isEmpty()) return UiText.StringResource(R.string.social_radar_empty_objects)
        val countLabel = UiText.PluralResource(
            R.plurals.social_radar_objects_nearby,
            nearbyObjects.size,
            nearbyObjects.size,
        )
        val nearest = findNearestObject(nearbyObjects)
            ?: return UiText.StringResource(R.string.social_radar_summary_base, countLabel)
        val meters = saturatingRoundedMeters(nearest.distanceMeters)
            ?: return UiText.StringResource(R.string.social_radar_summary_base, countLabel)
        val metersLabel = UiText.PluralResource(R.plurals.social_radar_meters, meters, meters)
        val self = selfPosition?.takeIf { it.size >= 2 && it[0].isFinite() && it[1].isFinite() }
            ?: return UiText.StringResource(R.string.social_radar_summary_nearest, countLabel, metersLabel)
        val dx = (nearest.worldPos.x - self[0]).toDouble()
        val dy = (nearest.worldPos.y - self[1]).toDouble()
        return if (dx == 0.0 && dy == 0.0) {
            UiText.StringResource(R.string.social_radar_summary_nearest_here, countLabel, metersLabel)
        } else {
            val bearing = compassBearing(dx, dy)
            if (bearing == null) {
                UiText.StringResource(R.string.social_radar_summary_nearest, countLabel, metersLabel)
            } else {
                UiText.StringResource(R.string.social_radar_summary_nearest_bearing, countLabel, metersLabel, UiText.StringResource(bearing))
            }
        }
    }

    /**
     * Nearest object by a usable distance only: a non-finite or negative
     * wire distance is unknown, not "farthest", so an all-unknown list
     * has no nearest instead of reporting a corrupt entry.
     */
    fun findNearestObject(nearbyObjects: List<AreaSearchItem>): AreaSearchItem? = nearbyObjects
        .filter { it.distanceMeters.isFinite() && it.distanceMeters >= 0f }
        .minByOrNull { it.distanceMeters }

    fun summarizeRadar(
        nearby: List<NearbyAvatar>,
        selfPosition: FloatArray?,
        friendIds: Set<UUID> = emptySet(),
        mutedIds: Set<UUID> = emptySet(),
    ): UiText {
        if (nearby.isEmpty()) return UiText.StringResource(R.string.social_radar_empty_avatars)

        val countLabel = UiText.PluralResource(
            R.plurals.social_radar_avatars_nearby,
            nearby.size,
            nearby.size,
        )

        val friendCount = if (friendIds.isNotEmpty()) {
            nearby.count { it.id in friendIds && it.id !in mutedIds }
        } else {
            0
        }
        val blockedCount = if (mutedIds.isNotEmpty()) {
            nearby.count { it.id in mutedIds }
        } else {
            0
        }
        val roleBreakdown: UiText? = when {
            friendCount > 0 && blockedCount > 0 -> UiText.StringResource(
                R.string.social_radar_list_join,
                UiText.PluralResource(R.plurals.social_radar_friends_count, friendCount, friendCount),
                UiText.PluralResource(R.plurals.social_radar_blocked_count, blockedCount, blockedCount),
            )

            friendCount > 0 -> UiText.PluralResource(R.plurals.social_radar_friends_count, friendCount, friendCount)

            blockedCount > 0 -> UiText.PluralResource(R.plurals.social_radar_blocked_count, blockedCount, blockedCount)

            else -> null
        }

        fun baseSummary(): UiText = if (roleBreakdown != null) {
            UiText.StringResource(R.string.social_radar_summary_with_roles, countLabel, roleBreakdown)
        } else {
            UiText.StringResource(R.string.social_radar_summary_base, countLabel)
        }

        fun nearestSummary(metersLabel: UiText): UiText = if (roleBreakdown != null) {
            UiText.StringResource(R.string.social_radar_summary_nearest_roles, countLabel, metersLabel, roleBreakdown)
        } else {
            UiText.StringResource(R.string.social_radar_summary_nearest, countLabel, metersLabel)
        }

        val self = selfPosition?.takeIf {
            it.size >= 2 && it[0].isFinite() && it[1].isFinite()
        }

        fun effectiveDistance(avatar: NearbyAvatar): Double? {
            avatar.distance?.takeIf { it.isFinite() && it >= 0.0 }?.let { return it }
            if (self == null) return null
            val dx = (avatar.x - self[0]).toDouble()
            val dy = (avatar.y - self[1]).toDouble()
            val computed = if (self.size >= 3 && self[2].isFinite()) {
                val dz = (avatar.z - self[2]).toDouble()
                hypot(hypot(dx, dy), dz)
            } else {
                hypot(dx, dy)
            }
            // A non-finite computed distance is unknown; letting it into
            // the min comparison would poison the nearest pick.
            return computed.takeIf { it.isFinite() }
        }

        val nearest = nearby.minByOrNull { effectiveDistance(it) ?: Double.MAX_VALUE }
            ?: return baseSummary()

        val nearestDistance = effectiveDistance(nearest)
        if (self == null) {
            if (nearestDistance == null) return baseSummary()
            val meters = saturatingRoundedMeters(nearestDistance) ?: return baseSummary()
            return nearestSummary(UiText.PluralResource(R.plurals.social_radar_meters, meters, meters))
        }

        val dx = (nearest.x - self[0]).toDouble()
        val dy = (nearest.y - self[1]).toDouble()
        val meters = saturatingRoundedMeters(nearestDistance ?: hypot(dx, dy)) ?: return baseSummary()
        val metersLabel = UiText.PluralResource(R.plurals.social_radar_meters, meters, meters)
        return if (dx == 0.0 && dy == 0.0) {
            if (roleBreakdown != null) {
                UiText.StringResource(
                    R.string.social_radar_summary_nearest_here_roles,
                    countLabel,
                    metersLabel,
                    roleBreakdown,
                )
            } else {
                UiText.StringResource(R.string.social_radar_summary_nearest_here, countLabel, metersLabel)
            }
        } else {
            val bearing = compassBearing(dx, dy)
            if (bearing == null) {
                nearestSummary(metersLabel)
            } else if (roleBreakdown != null) {
                UiText.StringResource(
                    R.string.social_radar_summary_nearest_bearing_roles,
                    countLabel,
                    metersLabel,
                    UiText.StringResource(bearing),
                    roleBreakdown,
                )
            } else {
                UiText.StringResource(
                    R.string.social_radar_summary_nearest_bearing,
                    countLabel,
                    metersLabel,
                    UiText.StringResource(bearing),
                )
            }
        }
    }

    fun findNearestAvatar(nearby: List<NearbyAvatar>, selfPosition: FloatArray?): NearbyAvatar? {
        if (nearby.isEmpty()) return null
        val self = selfPosition?.takeIf {
            it.size >= 2 && it[0].isFinite() && it[1].isFinite()
        }
        return nearby
            .mapNotNull { avatar ->
                val distance = avatar.distance?.takeIf { it.isFinite() && it >= 0.0 }
                    ?: if (self != null) {
                        hypot(
                            (avatar.x - self[0]).toDouble(),
                            (avatar.y - self[1]).toDouble(),
                        ).takeIf { it.isFinite() }
                    } else {
                        null
                    }
                distance?.let { avatar to it }
            }
            .minByOrNull { it.second }
            ?.first
    }

    data class RadarCanvasSemanticsLabels(
        val nearestObjectFallback: String = "nearest object",
        val nearestResidentFallback: String = "nearest resident",
        val formatSelectTarget: (String) -> String = { "Select $it" },
        val teleportToCenter: String = "Teleport to region center",
        val walkToCenter: String = "Walk to region center",
        val objectRadarMode: String = "Object radar mode",
        val tapModeTeleport: String = "Tap mode: Teleport",
        val tapModeWalkTo: String = "Tap mode: Walk To",
    ) {
        companion object {
            val DEFAULT = RadarCanvasSemanticsLabels()
        }
    }

    fun buildRadarCanvasSemantics(
        summary: String,
        nearestAvatar: NearbyAvatar? = null,
        nearestObject: AreaSearchItem? = null,
        isObjectMode: Boolean = false,
        tapToTeleportMode: Boolean = false,
        hideNames: Boolean = false,
        onSelectNearest: ((NearbyAvatar) -> Unit)? = null,
        onSelectNearestObject: ((AreaSearchItem) -> Unit)? = null,
        onActivateCenter: (() -> Unit)? = null,
        labels: RadarCanvasSemanticsLabels = RadarCanvasSemanticsLabels.DEFAULT,
    ): SemanticsPropertyReceiver.() -> Unit = {
        contentDescription = summary
        val actions = buildList {
            if (isObjectMode) {
                if (nearestObject != null && onSelectNearestObject != null) {
                    val objName = nearestObject.name.takeIf { it.isNotBlank() } ?: labels.nearestObjectFallback
                    add(
                        CustomAccessibilityAction(labels.formatSelectTarget(objName)) {
                            onSelectNearestObject(nearestObject)
                            true
                        },
                    )
                }
            } else {
                if (nearestAvatar != null && onSelectNearest != null) {
                    val targetName = if (hideNames) {
                        labels.nearestResidentFallback
                    } else {
                        nearestAvatar.name?.takeIf { it.isNotBlank() } ?: labels.nearestResidentFallback
                    }
                    add(
                        CustomAccessibilityAction(labels.formatSelectTarget(targetName)) {
                            onSelectNearest(nearestAvatar)
                            true
                        },
                    )
                }
                if (onActivateCenter != null) {
                    val centerLabel = if (tapToTeleportMode) {
                        labels.teleportToCenter
                    } else {
                        labels.walkToCenter
                    }
                    add(
                        CustomAccessibilityAction(centerLabel) {
                            onActivateCenter()
                            true
                        },
                    )
                }
            }
        }
        if (actions.isNotEmpty()) {
            stateDescription = when {
                isObjectMode -> labels.objectRadarMode
                tapToTeleportMode -> labels.tapModeTeleport
                else -> labels.tapModeWalkTo
            }
            customActions = actions
        } else {
            role = Role.Image
        }
    }

    fun handleRadarKeyEvent(
        key: Key,
        type: KeyEventType,
        onActivate: () -> Unit,
    ): Boolean {
        if (type != KeyEventType.KeyDown) return false
        return when (key) {
            Key.Enter, Key.Spacebar, Key.DirectionCenter -> {
                onActivate()
                true
            }

            else -> false
        }
    }
}

@Composable
fun AutoPilotStatusBanner(
    autoPilot: AutoPilotState,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tracker = remember { AutoPilotAnnouncementTracker() }
    var liveAnnouncement by remember { mutableStateOf("") }
    val snapshot = AutoPilotAnnouncementHelper.snapshotForAutoPilot(
        autoPilot,
        autoPilotAnnouncementLabels(),
    )
    LaunchedEffect(snapshot.key) {
        tracker.onTransition(snapshot)?.let { liveAnnouncement = it }
    }
    TransitionPoliteAnnouncer(
        announcement = liveAnnouncement,
        modifier = Modifier.testTag("autopilot_live_status"),
    )
    if (autoPilot is AutoPilotState.Idle) return
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("autopilot_status_banner"),
        color = cs.secondaryContainer,
        contentColor = cs.onSecondaryContainer,
        tonalElevation = 2.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.AutoMirrored.Filled.DirectionsWalk, contentDescription = null, modifier = Modifier.size(18.dp))
                val label = when (autoPilot) {
                    is AutoPilotState.Following ->
                        stringResource(
                            R.string.autopilot_following_status,
                            autoPilot.targetName,
                            LocaleFormatters.formatMeters(autoPilot.distanceMeters),
                        )

                    is AutoPilotState.WalkingTo ->
                        stringResource(
                            R.string.autopilot_walking_status,
                            autoPilot.label,
                            LocaleFormatters.formatMeters(autoPilot.distanceMeters),
                        )

                    AutoPilotState.Idle -> ""
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ThemedButton(
                onClick = onStop,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("autopilot_stop_button"),
                variant = ThemedButtonVariant.TONAL,
            ) {
                Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.social_people_stop))
            }
        }
    }
}

/** Five unified social sections hosted inside [PeopleHubScreen]. */
enum class PeopleHubTab(@param:androidx.annotation.StringRes val labelRes: Int) {
    FRIENDS(R.string.social_people_hub_tab_friends),
    NEARBY(R.string.social_people_hub_tab_nearby),
    GROUPS(R.string.social_people_hub_tab_groups),
    RECENT(R.string.social_people_hub_tab_recent),
    CONTACTS(R.string.social_people_hub_tab_contacts),
}

/**
 * Unified People hub uniting Friends, Nearby (Radar), Groups, Recent, and Contacts under one navigation
 * destination (phone `Tab.PEOPLE` and wide-screen `SplitCockpitPane.PEOPLE`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeopleHubScreen(host: ViewerHost) {
    val friends by host.session.friends.collectAsState()
    val nearby by host.session.nearby.collectAsState()
    val groups by host.session.groups.collectAsState()
    val recentPeople by host.session.recentPeople.collectAsState()
    val offers by host.session.offers.collectAsState()
    val pendingFriendOfferCount = remember(offers) { offers.count { it is PendingOffer.Friend } }
    val unreadNotices by host.session.unreadNoticeCount.collectAsState()
    val autoPilot by host.session.autoPilot.collectAsState()
    val requestedSubTab by host.peopleHubTab.collectAsState()
    var selectedTab by rememberSaveable { mutableStateOf(PeopleHubTab.FRIENDS) }

    LaunchedEffect(requestedSubTab) {
        requestedSubTab?.let { target ->
            selectedTab = target
            host.peopleHubTab.value = null
        }
    }
    LaunchedEffect(selectedTab) {
        host.activePeopleHubTab.value = selectedTab.name
    }
    DisposableEffect(Unit) {
        onDispose { host.activePeopleHubTab.value = null }
    }

    val localizedLabels = PeopleHubTab.entries.map { stringResource(it.labelRes) }
    val hubEntries = remember(localizedLabels) {
        PeopleHubTab.entries.mapIndexed { idx, tab ->
            val label = localizedLabels[idx]
            SubViewEntry(
                id = tab.name.lowercase(),
                label = label,
                shortLabel = label.uppercase(),
                code = (idx + 1).toString().padStart(2, '0'),
            )
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("people_hub_screen"),
    ) {
        if (selectedTab != PeopleHubTab.NEARBY) {
            AutoPilotStatusBanner(
                autoPilot = autoPilot,
                onStop = { host.session.stopAutoPilot("Auto-Pilot stopped") },
            )
        }
        ThemedSegmentedSubViewBar(
            entries = hubEntries,
            selectedId = selectedTab.name.lowercase(),
            onSelect = { selectedId ->
                PeopleHubTab.entries.firstOrNull { it.name.equals(selectedId, ignoreCase = true) }?.let {
                    selectedTab = it
                }
            },
            scrollable = true,
            labelProvider = { entry ->
                val hubTab = PeopleHubTab.entries.firstOrNull { it.name.equals(entry.id, ignoreCase = true) }
                val countSuffix = when (hubTab) {
                    PeopleHubTab.FRIENDS -> if (friends.isNotEmpty()) " (${friends.size})" else ""
                    PeopleHubTab.NEARBY -> if (nearby.isNotEmpty()) " (${nearby.size})" else ""
                    PeopleHubTab.GROUPS -> if (groups.isNotEmpty()) " (${groups.size})" else ""
                    PeopleHubTab.RECENT -> if (recentPeople.isNotEmpty()) " (${recentPeople.size})" else ""
                    PeopleHubTab.CONTACTS, null -> ""
                }
                "${entry.label}$countSuffix"
            },
            badgeCountProvider = { entry ->
                when (entry.id) {
                    PeopleHubTab.FRIENDS.name.lowercase() -> pendingFriendOfferCount
                    PeopleHubTab.GROUPS.name.lowercase() -> unreadNotices
                    else -> 0
                }
            },
            badgeTagProvider = { entry ->
                when (entry.id) {
                    PeopleHubTab.FRIENDS.name.lowercase() -> "people_tab_friends_badge"
                    PeopleHubTab.GROUPS.name.lowercase() -> "people_tab_groups_badge"
                    else -> null
                }
            },
            testTagProvider = { entry -> "people_hub_tab_${entry.id}" },
        )
        val saveableStateHolder = rememberSaveableStateHolder()
        Box(Modifier.weight(1f).fillMaxWidth()) {
            saveableStateHolder.SaveableStateProvider(selectedTab.name) {
                when (selectedTab) {
                    PeopleHubTab.FRIENDS -> FriendsScreen(host)
                    PeopleHubTab.NEARBY -> RadarScreen(host)
                    PeopleHubTab.GROUPS -> GroupsScreen(host)
                    PeopleHubTab.RECENT -> RecentPeopleScreen(host)
                    PeopleHubTab.CONTACTS -> ContactsScreen(host)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FriendsScreen(host: ViewerHost) {
    val sessionState by host.session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val friends by host.session.friends.collectAsState()
    val offers by host.session.offers.collectAsState()
    val pendingFriendOffers = remember(offers) { offers.filterIsInstance<PendingOffer.Friend>() }
    val contacts by host.contacts.collectAsState()
    val contactSetState by host.contactSetState.collectAsState()
    val mutedIds by host.session.mutedIds.collectAsState()
    var selectedFriendId by remember { mutableStateOf<UUID?>(null) }
    var selectedSetId by remember { mutableStateOf<String?>(null) }
    var showSetsManager by remember { mutableStateOf(false) }
    var confirmBatchTeleport by remember { mutableStateOf<Pair<ContactSet, List<Friend>>?>(null) }
    var batchTeleportFeedback by remember { mutableStateOf<AsyncActionFeedback>(AsyncActionFeedback.Idle) }
    var conferenceSelectMode by remember { mutableStateOf(false) }
    var selectedConferenceIds by remember { mutableStateOf<Set<UUID>>(emptySet()) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var sortOrder by rememberSaveable { mutableStateOf(FriendSortOrder.STATUS) }
    var sortMenuExpanded by remember { mutableStateOf(false) }
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activePeopleSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_PEOPLE] ?: "all"
    var profileOf by remember { mutableStateOf<Pair<UUID, String>?>(null) }
    var confirmRemoveFriend by remember { mutableStateOf<Friend?>(null) }
    val activeSet = remember(contactSetState.sets, selectedSetId) {
        selectedSetId?.let { id -> contactSetState.sets.firstOrNull { it.id == id } }
    }
    LaunchedEffect(contactSetState.sets, selectedSetId) {
        if (selectedSetId != null && contactSetState.sets.none { it.id == selectedSetId }) {
            selectedSetId = null
        }
    }
    val selectedFriend = remember(friends, selectedFriendId) {
        selectedFriendId?.let { id -> friends.firstOrNull { it.id == id } }
    }
    LaunchedEffect(friends, selectedFriendId) {
        if (selectedFriendId != null && friends.none { it.id == selectedFriendId }) {
            selectedFriendId = null
        }
    }
    if (showSetsManager) {
        ContactSetsManagerSheet(
            sets = contactSetState.sets,
            friends = friends,
            onCreateSet = { name, colorArgb, notifyPresence, sortByOnline ->
                host.createContactSet(
                    name = name,
                    colorArgb = colorArgb,
                    notifyPresence = notifyPresence,
                    sortByOnline = sortByOnline,
                )
            },
            onUpdateSet = { setId, name, colorArgb, notifyPresence, sortByOnline ->
                host.updateContactSet(
                    setId = setId,
                    name = name,
                    colorArgb = colorArgb,
                    notifyPresence = notifyPresence,
                    sortByOnline = sortByOnline,
                )
            },
            onDeleteSet = { setId -> host.deleteContactSet(setId) },
            onSetMembers = { setId, memberIds -> host.setContactSetMembers(setId, memberIds) },
            onDismiss = { showSetsManager = false },
        )
    }
    val localCtx = LocalContext.current
    confirmBatchTeleport?.let { (targetSet, recipients) ->
        BatchTeleportConfirmDialog(
            setName = targetSet.name,
            recipients = recipients,
            resolveDisplayName = { friend ->
                ContactSets.resolve(contactSetState, friend.id, isBlocked = friend.id in mutedIds)
                    .displayName(friend.name)
            },
            onConfirm = { message ->
                confirmBatchTeleport = null
                host.offerBatchTeleport(
                    recipientIds = recipients.map { it.id },
                    message = message,
                ) { sentCount ->
                    batchTeleportFeedback = AsyncActionFeedback.Success(
                        localCtx.resources.getQuantityString(
                            R.plurals.social_contact_sets_teleport_sent_feedback,
                            sentCount,
                            sentCount,
                        ),
                    )
                }
            },
            onDismiss = { confirmBatchTeleport = null },
        )
    }
    profileOf?.let { (id, name) -> ProfileDialog(host, id, name) { profileOf = null } }
    confirmRemoveFriend?.let { friend ->
        RemoveFriendConfirmationDialog(
            friendName = friend.name,
            isConnected = isConnected,
            onConfirmRemove = {
                if (runConnectedSessionAction(host.session) {
                        host.session.removeFriend(friend.id)
                    }
                ) {
                    if (selectedFriendId == friend.id) selectedFriendId = null
                    confirmRemoveFriend = null
                }
            },
            onDismiss = { confirmRemoveFriend = null },
        )
    }

    var pendingQuickFriendTp by remember { mutableStateOf<PendingTeleportPrompt?>(null) }
    HostTeleportPromptDispatcher(host, pendingQuickFriendTp) { pendingQuickFriendTp = null }

    val friendDetailContent: @Composable (Friend, () -> Unit, Modifier) -> Unit = { f, onClose, panelModifier ->
        FriendDetailSheetContent(
            host = host,
            friend = f,
            isConnected = isConnected,
            contacts = contacts,
            contactSetState = contactSetState,
            mutedIds = mutedIds,
            onClose = onClose,
            onOpenProfile = { id, name -> profileOf = id to name },
            onRequestRemoveFriend = { confirmRemoveFriend = it },
            onOpenSetsManager = { showSetsManager = true },
            modifier = panelModifier,
        )
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val isExpanded = maxWidth >= 600.dp
        val cs = MaterialTheme.colorScheme
        val friendListColumn: @Composable (Modifier) -> Unit = { listMod ->
            Column(listMod) {
                if (!isConnected) {
                    SimulatorReconnectingBanner(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        testTag = "people_friends_reconnecting_banner",
                    )
                }
                FriendsHeaderSection(
                    host = host,
                    friends = friends,
                    conferenceSelectMode = conferenceSelectMode,
                    onToggleConferenceSelect = {
                        conferenceSelectMode = !conferenceSelectMode
                        selectedConferenceIds = emptySet()
                        if (conferenceSelectMode) selectedFriendId = null
                    },
                    sortOrder = sortOrder,
                    sortMenuExpanded = sortMenuExpanded,
                    onSortMenuExpandedChange = { sortMenuExpanded = it },
                    onSelectSortOrder = { sortOrder = it },
                    searchQuery = searchQuery,
                    onSearchQueryChange = { searchQuery = it },
                    onAddFriend = {
                        host.subViews.select(ScreenSubViewRegistry.SCREEN_SEARCH, "people")
                        host.requestAppNavigation(tab = "MORE", moreScreen = "GRID_SEARCH")
                    },
                )
                HorizontalDivider(color = cs.outlineVariant)
                PendingFriendRequestsBanner(
                    pendingOffers = pendingFriendOffers,
                    isConnected = isConnected,
                    onAccept = { offer ->
                        val _ = runConnectedSessionAction(host.session) {
                            host.session.acceptOffer(offer)
                        }
                    },
                    onDecline = { offer ->
                        val _ = runConnectedSessionAction(host.session) {
                            host.session.declineOffer(offer)
                        }
                    },
                )
                ContactSetFilterBar(
                    sets = contactSetState.sets,
                    selectedSetId = selectedSetId,
                    friends = friends,
                    onSelectSet = { nextId ->
                        selectedSetId = nextId
                        batchTeleportFeedback = AsyncActionFeedback.Idle
                    },
                    onOpenManager = { showSetsManager = true },
                )
                activeSet?.let { currentSet ->
                    val onlineRecipients = remember(currentSet, friends, host.session.selfId) {
                        ContactSets.onlineBatchRecipients(
                            set = currentSet,
                            friends = friends,
                            selfId = host.session.selfId,
                        )
                    }
                    ContactSetBatchActionBar(
                        set = currentSet,
                        onlineRecipients = onlineRecipients,
                        isConnected = isConnected,
                        feedback = batchTeleportFeedback,
                        onDismissFeedback = { batchTeleportFeedback = AsyncActionFeedback.Idle },
                        onStartConference = {
                            val sid = runCatching {
                                host.session.startConferenceSession(
                                    participantIds = onlineRecipients.map { it.id },
                                    title = currentSet.name,
                                )
                            }.getOrNull()
                            if (sid != null) {
                                val title = host.session.conferenceSessions.value[sid]?.title.orEmpty()
                                host.conferenceTarget.value = sid to title
                            }
                        },
                        onRequestBatchTeleport = {
                            if (onlineRecipients.isNotEmpty()) {
                                confirmBatchTeleport = currentSet to onlineRecipients
                            }
                        },
                    )
                }
                val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
                val defaultLocale = Locale.getDefault()
                val visibleFriends = remember(friends, activePeopleSubView, searchQuery, sortOrder, activeSet, contactSetState, activeLocaleTags, defaultLocale) {
                    filterAndSortFriends(
                        friends = friends,
                        activePeopleSubView = activePeopleSubView,
                        searchQuery = searchQuery,
                        sortOrder = sortOrder,
                        activeSet = activeSet,
                        contactSetState = contactSetState,
                        locale = defaultLocale,
                    )
                }
                if (visibleFriends.isEmpty()) {
                    val emptyFriendsMessage = when {
                        searchQuery.isNotBlank() -> stringResource(R.string.social_people_friends_search_empty)

                        activeSet != null -> stringResource(
                            R.string.social_contact_sets_no_friends_in_set,
                            LocaleFormatters.isolateBidi(activeSet.name),
                        )

                        activePeopleSubView == "online" -> stringResource(R.string.social_people_friends_online_empty)

                        activePeopleSubView == "offline" -> stringResource(R.string.social_people_friends_offline_empty)

                        else -> stringResource(R.string.social_people_friends_list_empty)
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        LinkpointStateBlock(message = emptyFriendsMessage, modifier = Modifier.fillMaxSize())
                    }
                } else {
                    val look = LocalLinkpointLook.current
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        LazyColumn(
                            modifier = Modifier
                                .then(look.measure?.let { Modifier.widthIn(max = it) } ?: Modifier)
                                .fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(look.listSpacing),
                        ) {
                            items(visibleFriends, key = { it.id }) { f ->
                                val blocked = f.id in mutedIds
                                val resolvedSet = ContactSets.resolve(contactSetState, f.id, isBlocked = blocked)
                                val isConferenceSelected = conferenceSelectMode && f.id in selectedConferenceIds
                                val isSelected = if (conferenceSelectMode) isConferenceSelected else selectedFriend?.id == f.id
                                FriendListCard(
                                    friend = f,
                                    selfId = host.session.selfId,
                                    isConnected = isConnected,
                                    blocked = blocked,
                                    resolvedSet = resolvedSet,
                                    conferenceSelectMode = conferenceSelectMode,
                                    isConferenceSelected = isConferenceSelected,
                                    isSelected = isSelected,
                                    onRowClick = {
                                        if (conferenceSelectMode) {
                                            if (f.id != host.session.selfId) {
                                                selectedConferenceIds = if (f.id in selectedConferenceIds) {
                                                    selectedConferenceIds - f.id
                                                } else {
                                                    selectedConferenceIds + f.id
                                                }
                                            }
                                        } else {
                                            selectedFriendId = f.id
                                        }
                                    },
                                    onQuickMessage = {
                                        host.imTarget.value = f.id to (f.name ?: "")
                                    },
                                    onQuickOfferTeleport = {
                                        pendingQuickFriendTp = PendingTeleportPrompt(
                                            targetId = f.id,
                                            recipientName = f.name.orEmpty(),
                                            mode = TeleportMessageMode.OFFER,
                                            isFriend = true,
                                        )
                                    },
                                    onToggleRight = { updatedMask ->
                                        val _ = runConnectedSessionAction(host.session) {
                                            host.session.grantFriendRights(f.id, updatedMask)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
                if (conferenceSelectMode) {
                    ConferenceSelectionActionBar(
                        selectedCount = selectedConferenceIds.size,
                        onStart = {
                            val sid = runCatching {
                                host.session.startConferenceSession(selectedConferenceIds)
                            }.getOrNull()
                            if (sid != null) {
                                val title = host.session.conferenceSessions.value[sid]?.title.orEmpty()
                                conferenceSelectMode = false
                                selectedConferenceIds = emptySet()
                                host.conferenceTarget.value = sid to title
                            }
                        },
                        onCancel = {
                            conferenceSelectMode = false
                            selectedConferenceIds = emptySet()
                        },
                        barTestTag = "friends_conference_action_bar",
                        buttonTestTag = "friends_conference_start_btn",
                    )
                }
            }
        }

        if (isExpanded) {
            Row(Modifier.fillMaxSize()) {
                friendListColumn(Modifier.weight(1f).fillMaxHeight())
                selectedFriend?.let { activeFriend ->
                    VerticalDivider(color = cs.outlineVariant)
                    Box(
                        modifier = Modifier
                            .width(340.dp)
                            .fillMaxHeight()
                            .padding(10.dp),
                    ) {
                        friendDetailContent(activeFriend, { selectedFriendId = null }, Modifier)
                    }
                }
            }
        } else {
            friendListColumn(Modifier.fillMaxSize())
            selectedFriend?.let { activeFriend ->
                val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                val friendPaneTitle = ContactSets.resolve(
                    contactSetState,
                    activeFriend.id,
                    isBlocked = activeFriend.id in mutedIds,
                ).displayName(activeFriend.name)
                ThemedBottomSheet(
                    onDismissRequest = { selectedFriendId = null },
                    paneTitleText = friendPaneTitle,
                    sheetState = sheetState,
                    delegateHeaderFocus = true,
                ) {
                    friendDetailContent(
                        activeFriend,
                        { selectedFriendId = null },
                        Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun FriendsHeaderSection(
    host: ViewerHost,
    friends: List<Friend>,
    conferenceSelectMode: Boolean,
    onToggleConferenceSelect: () -> Unit,
    sortOrder: FriendSortOrder,
    sortMenuExpanded: Boolean,
    onSortMenuExpandedChange: (Boolean) -> Unit,
    onSelectSortOrder: (FriendSortOrder) -> Unit,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onAddFriend: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val onlineCount = remember(friends) { friends.count { it.online == true } }
    // Stacked header: the name gets the full panel width on its own line and the
    // actions flow underneath. A side-by-side row starved the weighted name text
    // to ~1 character on narrow panels (rail + phone width), wrapping the own
    // name one letter per line (Vince, 2.0.490).
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = host.session.selfName?.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.tab_friends),
                style = MaterialTheme.typography.titleSmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("friends_self_name_header"),
            )
            Text(
                text = pluralStringResource(
                    R.plurals.social_people_friends_online_summary,
                    friends.size,
                    onlineCount,
                    friends.size,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("friends_online_summary"),
            )
        }
        ThemedFlowActionRow(
            horizontalSpacing = 8.dp,
            verticalSpacing = 8.dp,
        ) {
            ThemedButton(
                onClick = onAddFriend,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("friends_add_friend_button"),
                variant = ThemedButtonVariant.PRIMARY,
            ) {
                Icon(Icons.Filled.PersonAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.social_people_add_friend))
            }
            ThemedHudChip(
                label = stringResource(
                    if (conferenceSelectMode) R.string.social_conference_cancel else R.string.social_conference_select,
                ),
                icon = Icons.Filled.Groups,
                checked = conferenceSelectMode,
                onClick = onToggleConferenceSelect,
                modifier = Modifier.testTag("friends_conference_select_toggle"),
            )
            Box {
                val currentSortLabel = stringResource(sortOrder.labelRes)
                ThemedHudChip(
                    label = stringResource(R.string.social_people_friends_sort_button, currentSortLabel),
                    icon = Icons.AutoMirrored.Filled.Sort,
                    active = sortOrder != FriendSortOrder.STATUS,
                    stateDescription = currentSortLabel,
                    onClick = { onSortMenuExpandedChange(true) },
                    trailingContent = {
                        Icon(
                            imageVector = Icons.Filled.ArrowDropDown,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("friends_sort_button"),
                )
                ThemedDropdownMenu(
                    expanded = sortMenuExpanded,
                    onDismissRequest = { onSortMenuExpandedChange(false) },
                ) {
                    FriendSortOrder.entries.forEach { order ->
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(order.labelRes)) },
                            selected = sortOrder == order,
                            leadingIcon = if (sortOrder == order) {
                                {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = null,
                                    )
                                }
                            } else {
                                null
                            },
                            onClick = {
                                onSelectSortOrder(order)
                                onSortMenuExpandedChange(false)
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("friends_sort_option_${order.name.lowercase(Locale.ROOT)}"),
                        )
                    }
                }
            }
            ThemedButton(
                onClick = host::openOwnProfile,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("people_my_profile_button"),
                variant = ThemedButtonVariant.TONAL,
            ) {
                Icon(Icons.Filled.AccountCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.social_people_my_profile))
            }
        }
        ThemedTextField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            label = { Text(stringResource(R.string.social_people_friends_search_label)) },
            placeholder = { Text(stringResource(R.string.social_people_friends_search_placeholder)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    ThemedIconButton(
                        onClick = { onSearchQueryChange("") },
                        modifier = Modifier.testTag("friends_search_clear_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Clear,
                            contentDescription = stringResource(R.string.social_people_friends_search_clear),
                        )
                    }
                }
            },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .worldTextInputFocus(host.worldInput)
                .testTag("friends_search_input"),
        )
    }
}

@Composable
private fun PendingFriendRequestsBanner(
    pendingOffers: List<PendingOffer.Friend>,
    isConnected: Boolean,
    onAccept: (PendingOffer.Friend) -> Unit,
    onDecline: (PendingOffer.Friend) -> Unit,
) {
    if (pendingOffers.isEmpty()) return
    val cs = MaterialTheme.colorScheme
    val residentFallback = stringResource(R.string.social_people_resident_fallback)
    val acceptLabel = stringResource(R.string.social_people_pending_requests_accept)
    val declineLabel = stringResource(R.string.social_people_pending_requests_decline)

    ThemedCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("friends_pending_requests_banner"),
        containerColor = cs.subtleContainerTint(ContainerTone.PRIMARY),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedSectionTitle(
                title = pluralStringResource(
                    R.plurals.social_people_pending_requests_title,
                    pendingOffers.size,
                    pendingOffers.size,
                ),
            )
            pendingOffers.forEachIndexed { index, offer ->
                if (index > 0) {
                    HorizontalDivider(color = cs.outlineVariant)
                }
                val senderName = offer.fromName.ifBlank { residentFallback }
                val acceptCd = AccessibleControlsDefaults.formatEntityActionLabel(
                    acceptLabel,
                    senderName,
                    residentFallback,
                )
                val declineCd = AccessibleControlsDefaults.formatEntityActionLabel(
                    declineLabel,
                    senderName,
                    residentFallback,
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("friends_pending_request_${offer.id}"),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = senderName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (offer.text.isNotBlank()) {
                        Text(
                            text = offer.text,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    ThemedFlowActionRow(
                        horizontalSpacing = 8.dp,
                        verticalSpacing = 6.dp,
                    ) {
                        ThemedButton(
                            onClick = { onAccept(offer) },
                            enabled = isConnected,
                            variant = ThemedButtonVariant.PRIMARY,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .semantics { contentDescription = acceptCd }
                                .testTag("friends_pending_accept_${offer.id}"),
                        ) {
                            Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(acceptLabel)
                        }
                        ThemedButton(
                            onClick = { onDecline(offer) },
                            enabled = isConnected,
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .semantics { contentDescription = declineCd }
                                .testTag("friends_pending_decline_${offer.id}"),
                        ) {
                            Icon(Icons.Filled.Clear, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(declineLabel)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FriendListCard(
    friend: Friend,
    selfId: UUID?,
    isConnected: Boolean,
    blocked: Boolean,
    resolvedSet: ResolvedContactSetInfo,
    conferenceSelectMode: Boolean,
    isConferenceSelected: Boolean,
    isSelected: Boolean,
    onRowClick: () -> Unit,
    onQuickMessage: () -> Unit,
    onQuickOfferTeleport: () -> Unit,
    onToggleRight: (Int) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val displayName = resolvedSet.displayName(friend.name)
    val residentFallback = stringResource(R.string.social_people_resident_fallback)
    val presenceLabel = when (friend.online) {
        true -> "Online"
        false -> "Offline"
        null -> "Status unknown"
    }

    ThemedCard(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(look.cardShape)
            .semantics { selected = isSelected }
            .audioClickable(role = Role.Button, onClick = onRowClick)
            .testTag("friend_row_${friend.id}"),
        containerColor = when {
            isConferenceSelected -> cs.subtleContainerTint(ContainerTone.PRIMARY)
            isSelected -> cs.subtleContainerTint(ContainerTone.SECONDARY)
            else -> null
        },
        contentPadding = PaddingValues(0.dp), // guardrail-allow-zero-padding: SafeListItem applies densityTokens row padding
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SafeListItem(
                headlineContent = {
                    Column {
                        Text(
                            text = displayName,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (resolvedSet.hasAlias && !friend.name.isNullOrBlank()) {
                            Text(
                                text = friend.name ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                supportingContent = {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ThemedStatusBadge(
                            label = presenceLabel,
                            icon = if (friend.online == true) Icons.Filled.Check else null,
                            tone = if (friend.online == true) StatusBadgeTone.POSITIVE else StatusBadgeTone.NEUTRAL,
                            stateDescriptionText = presenceLabel,
                        )
                        if (blocked) {
                            val blockedLabel = stringResource(R.string.social_people_badge_blocked)
                            ThemedStatusBadge(
                                label = blockedLabel,
                                icon = Icons.Filled.Block,
                                tone = StatusBadgeTone.ERROR,
                                stateDescriptionText = blockedLabel,
                            )
                        } else {
                            for (set in resolvedSet.sets.take(3)) {
                                ContactSetBadge(
                                    set = set,
                                    modifier = Modifier.testTag("friend_set_badge_${friend.id}_${set.id}"),
                                )
                            }
                        }
                    }
                },
                leadingContent = {
                    if (conferenceSelectMode) {
                        Icon(
                            imageVector = if (isConferenceSelected) {
                                Icons.Filled.CheckCircle
                            } else {
                                Icons.Filled.RadioButtonUnchecked
                            },
                            contentDescription = null,
                            tint = if (isConferenceSelected) cs.primary else cs.onSurfaceVariant,
                        )
                    } else {
                        Box(Modifier.size(40.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(LocalLinkpointLook.current.badgeShape)
                                    .background(cs.surfaceContainerHigh),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Person,
                                    contentDescription = null,
                                    tint = cs.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            val markerColor = when {
                                blocked -> cs.error

                                resolvedSet.colorArgb != null -> rememberContrastSafeContactColor(
                                    colorArgb = resolvedSet.colorArgb!!,
                                    surface = cs.surfaceContainerHigh,
                                    minRatio = ColorContrast.WCAG_AA_CHROME,
                                )

                                friend.online == true -> LocalLinkpoint.current.ok

                                else -> cs.outlineVariant
                            }
                            RadarMarkerIcon(
                                kind = if (blocked) RadarMarkerKind.BLOCKED else RadarMarkerKind.FRIEND,
                                color = markerColor,
                                outlineColor = cs.onSurfaceVariant,
                                modifier = Modifier.align(Alignment.BottomEnd),
                            )
                        }
                    }
                },
                trailingContent = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.testTag("friend_more_${friend.id}"),
                    )
                },
                containerColor = Color.Transparent,
            )
            if (!conferenceSelectMode) {
                val onlineGranted = (friend.rightsGiven and FriendRights.ONLINE) != 0
                val mapGranted = (friend.rightsGiven and FriendRights.MAP) != 0
                val modifyGranted = (friend.rightsGiven and FriendRights.MODIFY) != 0
                val seeOnlineLabel = stringResource(R.string.social_people_see_online)
                val mapLocationLabel = stringResource(R.string.social_people_map_location)
                val modifyObjectsLabel = stringResource(R.string.social_people_modify_objects)
                val messageLabel = stringResource(R.string.social_people_message)
                val offerTpLabel = stringResource(R.string.social_people_offer_teleport)

                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ThemedHudChip(
                        label = stringResource(R.string.social_people_perm_short_online),
                        checked = onlineGranted,
                        enabled = isConnected,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            seeOnlineLabel,
                            friend.name,
                            residentFallback,
                        ),
                        onClick = { onToggleRight(friend.rightsGiven xor FriendRights.ONLINE) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("friend_row_perm_online_${friend.id}"),
                    )
                    ThemedHudChip(
                        label = stringResource(R.string.social_people_perm_short_map),
                        checked = mapGranted,
                        enabled = isConnected,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            mapLocationLabel,
                            friend.name,
                            residentFallback,
                        ),
                        onClick = { onToggleRight(friend.rightsGiven xor FriendRights.MAP) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("friend_row_perm_map_${friend.id}"),
                    )
                    ThemedHudChip(
                        label = stringResource(R.string.social_people_perm_short_edit),
                        checked = modifyGranted,
                        enabled = isConnected,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            modifyObjectsLabel,
                            friend.name,
                            residentFallback,
                        ),
                        onClick = { onToggleRight(friend.rightsGiven xor FriendRights.MODIFY) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("friend_row_perm_modify_${friend.id}"),
                    )
                    ThemedHudChip(
                        label = messageLabel,
                        icon = Icons.AutoMirrored.Filled.Chat,
                        active = true,
                        enabled = friend.name != null,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            messageLabel,
                            friend.name,
                            residentFallback,
                        ),
                        onClick = onQuickMessage,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("friend_row_im_${friend.id}"),
                    )
                    ThemedHudChip(
                        label = offerTpLabel,
                        icon = Icons.Filled.Place,
                        enabled = isConnected && friend.id != selfId,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            offerTpLabel,
                            friend.name,
                            residentFallback,
                        ),
                        onClick = onQuickOfferTeleport,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("friend_row_offer_tp_${friend.id}"),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FriendDetailSheetContent(
    host: ViewerHost,
    friend: Friend,
    isConnected: Boolean,
    contacts: List<Contact>,
    contactSetState: ContactSetState,
    mutedIds: Set<UUID>,
    onClose: () -> Unit,
    onOpenProfile: (UUID, String) -> Unit,
    onRequestRemoveFriend: (Friend) -> Unit,
    onOpenSetsManager: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val saved = contacts.any { it.id == friend.id.toString() }
    val blocked = friend.id in mutedIds
    val resolvedSetInfo = ContactSets.resolve(contactSetState, friend.id, isBlocked = blocked)
    val residentFallback = stringResource(R.string.social_people_resident_fallback)
    val statusLabel = when (friend.online) {
        true -> "Online"
        false -> "Offline"
        null -> "Status unknown"
    } + if (blocked) " · Blocked" else ""
    val detailSubtitle = if (resolvedSetInfo.hasAlias && !friend.name.isNullOrBlank()) {
        "${friend.name} · $statusLabel"
    } else {
        statusLabel
    }
    var pendingFriendTp by remember(friend.id) { mutableStateOf<PendingTeleportPrompt?>(null) }
    var friendShareFeedback by remember(friend.id) { mutableStateOf<AsyncActionFeedback>(AsyncActionFeedback.Idle) }
    val shareFeedbackEvent by host.inventoryShareFeedback.collectAsState()
    var lastShareFeedbackSeq by remember(friend.id) { mutableLongStateOf(shareFeedbackEvent?.seq ?: 0L) }
    LaunchedEffect(shareFeedbackEvent, friend.id) {
        val fb = shareFeedbackEvent
        if (fb != null && fb.recipientId == friend.id && fb.seq > lastShareFeedbackSeq) {
            lastShareFeedbackSeq = fb.seq
            friendShareFeedback = if (fb.isError) {
                AsyncActionFeedback.Error(fb.message)
            } else {
                AsyncActionFeedback.Success(fb.message)
            }
        }
    }

    HostTeleportPromptDispatcher(host, pendingFriendTp) { pendingFriendTp = null }
    ThemedToolPanel(
        title = resolvedSetInfo.displayName(friend.name),
        subtitle = detailSubtitle,
        onClose = onClose,
        modifier = modifier
            .fillMaxWidth()
            .testTag("friend_detail_sheet"),
    ) {
        ThemedContentColumn(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalSpacing = 10.dp,
        ) {
            LinkpointInlineStatusBanner(
                feedback = friendShareFeedback,
                onDismiss = { friendShareFeedback = AsyncActionFeedback.Idle },
                testTag = "friend_share_feedback_banner",
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("friend_detail_section_social"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedSectionTitle(title = stringResource(R.string.social_people_detail_section_social))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val messageLabel = stringResource(R.string.social_people_message)
                    ThemedHudChip(
                        label = messageLabel,
                        icon = Icons.AutoMirrored.Filled.Chat,
                        active = true,
                        enabled = friend.name != null,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            messageLabel,
                            friend.name,
                            residentFallback,
                        ),
                        onClick = {
                            onClose()
                            host.imTarget.value = friend.id to (friend.name ?: "")
                        },
                        modifier = Modifier.testTag("friend_im_${friend.id}"),
                    )
                    val offerTpLabel = stringResource(R.string.social_people_offer_teleport)
                    ThemedHudChip(
                        label = offerTpLabel,
                        icon = Icons.Filled.Place,
                        enabled = isConnected && friend.id != host.session.selfId,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            offerTpLabel,
                            friend.name,
                            residentFallback,
                        ),
                        onClick = {
                            pendingFriendTp = PendingTeleportPrompt(
                                targetId = friend.id,
                                recipientName = friend.name.orEmpty(),
                                mode = TeleportMessageMode.OFFER,
                                isFriend = true,
                            )
                        },
                        modifier = Modifier.testTag("friend_offer_tp_${friend.id}"),
                    )
                    val requestTpLabel = stringResource(R.string.social_people_request_teleport)
                    ThemedHudChip(
                        label = requestTpLabel,
                        icon = Icons.AutoMirrored.Filled.Send,
                        enabled = isConnected && friend.id != host.session.selfId,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            requestTpLabel,
                            friend.name,
                            residentFallback,
                        ),
                        onClick = {
                            pendingFriendTp = PendingTeleportPrompt(
                                targetId = friend.id,
                                recipientName = friend.name.orEmpty(),
                                mode = TeleportMessageMode.REQUEST,
                                isFriend = true,
                            )
                        },
                        modifier = Modifier.testTag("friend_request_tp_${friend.id}"),
                    )
                    val locateOnMapLabel = stringResource(R.string.social_people_locate_on_map)
                    ThemedHudChip(
                        label = locateOnMapLabel,
                        icon = Icons.Filled.MyLocation,
                        enabled = canLocateFriendOnMap(friend, host.session.selfId),
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            locateOnMapLabel,
                            friend.name,
                            residentFallback,
                        ),
                        onClick = {
                            onClose()
                            host.locateFriendOnMap(friend.id)
                        },
                        modifier = Modifier.testTag("friend_locate_map_${friend.id}"),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("friend_detail_section_utilities"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedSectionTitle(title = stringResource(R.string.social_people_detail_section_utilities))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val payLabel = stringResource(R.string.social_people_pay_linden)
                    ThemedHudChip(
                        label = payLabel,
                        icon = Icons.Filled.AttachMoney,
                        enabled = friend.id != host.session.selfId,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            payLabel,
                            friend.name,
                            residentFallback,
                        ),
                        onClick = { host.openPaymentModal(PaymentTarget.Resident(friend.id, friend.name ?: "—")) },
                        modifier = Modifier.testTag("friend_pay_${friend.id}"),
                    )
                    val shareLabel = stringResource(R.string.inventory_share_action_short)
                    ThemedHudChip(
                        label = shareLabel,
                        icon = Icons.Filled.Share,
                        enabled = isConnected && friend.id != host.session.selfId && friend.id != Messages.NULL_UUID,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            shareLabel,
                            friend.name,
                            residentFallback,
                        ),
                        onClick = { host.openInventorySharePicker(friend.id, friend.name ?: "—") },
                        modifier = Modifier.testTag("friend_share_${friend.id}"),
                    )
                    val profileLabel = stringResource(R.string.social_people_profile)
                    ThemedHudChip(
                        label = profileLabel,
                        icon = Icons.Filled.Info,
                        enabled = friend.name != null,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            profileLabel,
                            friend.name,
                            residentFallback,
                        ),
                        onClick = { onOpenProfile(friend.id, friend.name ?: "") },
                        modifier = Modifier.testTag("friend_profile_${friend.id}"),
                    )
                    val saveContactLabel = stringResource(
                        if (saved) R.string.social_people_saved_contact else R.string.social_people_save_contact,
                    )
                    ThemedHudChip(
                        label = saveContactLabel,
                        icon = Icons.Filled.PersonAdd,
                        enabled = !saved && friend.name != null,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            saveContactLabel,
                            friend.name,
                            residentFallback,
                        ),
                        onClick = {
                            val now = System.currentTimeMillis()
                            val name = friend.name ?: return@ThemedHudChip
                            host.saveContact(Contact(friend.id.toString(), name, savedAt = now, updatedAt = now))
                        },
                        modifier = Modifier.testTag("friend_save_contact_${friend.id}"),
                    )
                }
            }

            HorizontalDivider(
                color = cs.outlineVariant,
                modifier = Modifier.testTag("friend_detail_moderation_divider"),
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("friend_detail_section_moderation"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedSectionTitle(title = stringResource(R.string.social_people_detail_section_moderation))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val blockLabel = stringResource(if (blocked) R.string.chat_action_unblock else R.string.chat_action_block)
                    ThemedHudChip(
                        label = blockLabel,
                        icon = Icons.Filled.Block,
                        accent = if (blocked) cs.primary else cs.error,
                        checked = blocked,
                        enabled = isConnected,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            blockLabel,
                            friend.name,
                            residentFallback,
                        ),
                        onClick = {
                            val label = friend.name.orEmpty()
                            val _ = runConnectedSessionAction(host.session) {
                                if (blocked) {
                                    host.session.unmuteEntity(friend.id, label)
                                } else {
                                    host.session.muteEntity(friend.id, label, isObject = false)
                                }
                            }
                        },
                        modifier = Modifier.testTag("friend_block_${friend.id}"),
                    )
                    val reportFriendLabel = stringResource(R.string.report_abuse_title)
                    ThemedHudChip(
                        label = reportFriendLabel,
                        icon = Icons.Filled.Flag,
                        accent = cs.error,
                        enabled = friend.id != host.session.selfId,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            reportFriendLabel,
                            friend.name,
                            residentFallback,
                        ),
                        onClick = {
                            host.openAbuseReport(
                                ViewerHost.AbuseReportTarget(
                                    abuserId = friend.id,
                                    abuserName = friend.name,
                                ),
                            )
                        },
                        modifier = Modifier.testTag("friend_report_abuse_${friend.id}"),
                    )
                    val removeFriendLabel = stringResource(R.string.social_people_remove_friend)
                    ThemedHudChip(
                        label = removeFriendLabel,
                        icon = Icons.Filled.PersonRemove,
                        accent = cs.error,
                        enabled = isConnected,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            removeFriendLabel,
                            friend.name,
                            residentFallback,
                        ),
                        onClick = { onRequestRemoveFriend(friend) },
                        modifier = Modifier.testTag("friend_remove_${friend.id}"),
                    )
                }
            }

            HorizontalDivider(color = cs.outlineVariant)
            FriendPermissionsSection(
                friend = friend,
                enabled = isConnected,
                onToggleRight = { updatedMask ->
                    val _ = runConnectedSessionAction(host.session) {
                        host.session.grantFriendRights(friend.id, updatedMask)
                    }
                },
                onlineSwitchTestTag = "friend_right_online_${friend.id}",
                mapSwitchTestTag = "friend_right_map_${friend.id}",
                modifySwitchTestTag = "friend_right_modify_${friend.id}",
            )

            FriendAliasAndSetsSection(
                friend = friend,
                resolved = resolvedSetInfo,
                allSets = contactSetState.sets,
                onSaveAlias = { alias -> host.setContactAlias(friend.id, alias) },
                onToggleSetMembership = { setId, isMember ->
                    host.setContactSetMembership(setId, friend.id, isMember)
                },
                onOpenSetsManager = onOpenSetsManager,
            )
        }
    }
}

internal class RadarElevationTagCache<T>(
    private val maxEntries: Int = MAX_ELEVATION_TAG_CACHE_ENTRIES,
) {
    private val entries = LinkedHashMap<Int, T>()

    val size: Int
        get() = entries.size

    fun getOrPut(zDelta: Int, compute: () -> T): T {
        entries[zDelta]?.let { return it }
        if (entries.size >= maxEntries) {
            entries.clear()
        }
        val computed = compute()
        entries[zDelta] = computed
        return computed
    }

    companion object {
        const val MAX_ELEVATION_TAG_CACHE_ENTRIES = 256
    }
}

@Composable
internal fun rememberRadarObjectSceneTick(
    isObjectMode: Boolean,
    scene: SceneStore,
): Int {
    var observedSceneVersion by remember(scene) { mutableLongStateOf(scene.version) }
    var objectTick by remember(scene) { mutableIntStateOf(0) }
    LaunchedEffect(isObjectMode, scene) {
        if (isObjectMode) {
            observedSceneVersion = scene.version
            while (true) {
                delay(1000)
                val currentVersion = scene.version
                if (currentVersion != observedSceneVersion) {
                    observedSceneVersion = currentVersion
                    objectTick++
                }
            }
        }
    }
    return objectTick
}

@Composable
fun RadarScreen(host: ViewerHost) {
    RadarScreenContent(host = host)
}

@OptIn(ExperimentalFoundationApi::class)
private class RadarUiState {
    var selectedObjectLocalId by mutableStateOf<Long?>(null)
    var moderationAvatarId by mutableStateOf<UUID?>(null)
    var moderationObjectLocalId by mutableStateOf<Long?>(null)
    var selectedAvatarId by mutableStateOf<UUID?>(null)
    var conferenceSelectMode by mutableStateOf(false)
    var selectedConferenceIds by mutableStateOf<Set<UUID>>(emptySet())
    var showAlertsSheet by mutableStateOf(false)
    var sortMenuExpanded by mutableStateOf(false)
    var listHasFocus by mutableStateOf(false)
    var profileOf by mutableStateOf<Pair<UUID, String>?>(null)
    var confirmRemoveFriendId by mutableStateOf<Pair<UUID, String>?>(null)
    var pendingTeleportPrompt by mutableStateOf<PendingTeleportPrompt?>(null)
    var confirmEstateBanTarget by mutableStateOf<Pair<UUID, String>?>(null)
    var pendingParcelBanTarget by mutableStateOf<PendingParcelBanTarget?>(null)
}

private fun radarBandColor(
    band: RadarDistanceBand,
    cs: ColorScheme,
    lp: LinkpointColors,
): Color = when (band) {
    RadarDistanceBand.WHISPER -> cs.primary
    RadarDistanceBand.CHAT -> lp.ok
    RadarDistanceBand.SHOUT -> cs.tertiary
    RadarDistanceBand.OUT_OF_RANGE -> cs.onSurfaceVariant
}

@Composable
internal fun RadarScreenContent(
    host: ViewerHost,
    onRadarPlotRecompose: (() -> Unit)? = null,
) {
    val uiState = remember { RadarUiState() }
    with(uiState) {
        val rawNearby by host.session.nearby.collectAsState()
        val friends by host.session.friends.collectAsState()
        val contactSetState by host.contactSetState.collectAsState()
        val avatarMarkColors by host.avatarMarkColors.collectAsState()
        val knownNames by host.session.knownNames.collectAsState()
        val subViewSelections by host.subViews.activeSubViews.collectAsState()
        val activeRadarSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_RADAR] ?: "avatar"
        val isObjectMode = activeRadarSubView == "object"
        val nearby = rawNearby
        val objectTick = rememberRadarObjectSceneTick(
            isObjectMode = isObjectMode,
            scene = host.session.scene,
        )
        val refPos by rememberQuantizedAgentPosition(host.session.agentPosition)
        val nearbyObjects by produceState<List<AreaSearchItem>>(
            initialValue = emptyList(),
            keys = arrayOf(isObjectMode, objectTick, knownNames, refPos),
        ) {
            value = if (!isObjectMode) {
                emptyList()
            } else {
                withContext(Dispatchers.Default) {
                    AreaSearchEngine.search(
                        scene = host.session.scene,
                        referencePos = refPos,
                        query = AreaSearchQuery(
                            includeObjects = true,
                            includeAvatars = false,
                        ),
                        nameLookup = { host.session.knownName(it) },
                    )
                }
            }
        }
        val mutedIds by host.session.mutedIds.collectAsState()
        val sessionState by host.session.state.collectAsState()
        val isConnected = sessionState == ConnectionState.CONNECTED
        val autoPilot by host.session.autoPilot.collectAsState()
        val activeBeacon by host.activeBeacon.collectAsState()
        val parcel by host.session.parcel.collectAsState()
        val region by host.session.region.collectAsState()
        val groups by host.session.groups.collectAsState()
        val estateCovenant by host.session.estateCovenant.collectAsState()
        val parcelBannedList by host.session.parcelBannedList.collectAsState()
        val canModerateLand = remember(parcel, groups, estateCovenant) {
            host.session.canManageParcel(parcel)
        }
        val canManageEstate = remember(region, host.session.selfId) {
            host.session.canManageEstate(region)
        }
        val rlvaEnabled by host.rlvaEnabled.collectAsState()
        val rlvaRestrictions by host.session.rlvaRestrictions.collectAsState()
        val hideNames = remember(rlvaEnabled, rlvaRestrictions) {
            rlvaEnabled && !host.session.rlva.canShowNames()
        }
        val hideLocation = remember(rlvaEnabled, rlvaRestrictions) {
            rlvaEnabled && !host.session.rlva.canShowLocation()
        }
        val cs = MaterialTheme.colorScheme
        val lp = LocalLinkpoint.current
        val layout = LocalLinkpointLayout.current
        val navChrome = layout.navChrome
        val crtEnabled = LocalCrtEffectsEnabled.current
        val decorativeMotionAllowed = LocalDecorativeMotionAllowed.current
        val primary = cs.primary
        val secondary = cs.secondary
        val tertiary = cs.tertiary
        val primaryContainer = cs.primaryContainer
        val outline = cs.outlineVariant
        val reticleStroke = lp.trackOutline
        val okColor = lp.ok
        val specularHighlight = lp.specularHighlight
        val selfFill = cs.primary
        val selfHalo = cs.background

        var searchQuery by rememberSaveable { mutableStateOf("") }
        var avatarFilter by rememberSaveable { mutableStateOf(RadarAvatarFilter.ALL) }
        var avatarSort by rememberSaveable { mutableStateOf(RadarAvatarSort.DISTANCE) }
        var objectFilter by rememberSaveable { mutableStateOf(RadarObjectFilter.ALL) }
        var objectSort by rememberSaveable { mutableStateOf(RadarObjectSort.DISTANCE) }
        var lastObjectMode by rememberSaveable { mutableStateOf(isObjectMode) }
        var portraitPlotExpanded by rememberSaveable { mutableStateOf(true) }
        val radarAlertChatRange by host.radarAlertChatRange.collectAsState()
        val radarAlertDrawDistance by host.radarAlertDrawDistance.collectAsState()
        val radarAlertRegion by host.radarAlertRegion.collectAsState()
        val radarAlertLocalChat by host.radarAlertLocalChat.collectAsState()
        val radarAlertToast by host.radarAlertToast.collectAsState()
        val radarAlertSound by host.radarAlertSound.collectAsState()
        val notifyRadarAlerts by host.notifyRadarAlerts.collectAsState()
        val radarAlertsActive = (radarAlertChatRange || radarAlertDrawDistance || radarAlertRegion) &&
            (radarAlertLocalChat || radarAlertToast || radarAlertSound || notifyRadarAlerts)
        LaunchedEffect(isObjectMode) {
            if (lastObjectMode != isObjectMode) {
                lastObjectMode = isObjectMode
                searchQuery = ""
                avatarFilter = RadarAvatarFilter.ALL
                avatarSort = RadarAvatarSort.DISTANCE
                objectFilter = RadarObjectFilter.ALL
                objectSort = RadarObjectSort.DISTANCE
                sortMenuExpanded = false
                if (isObjectMode) {
                    conferenceSelectMode = false
                    selectedConferenceIds = emptySet()
                    moderationAvatarId = null
                } else {
                    moderationObjectLocalId = null
                }
            }
        }
        LaunchedEffect(hideNames, isObjectMode) {
            if (hideNames && !isObjectMode && searchQuery.isNotEmpty()) {
                searchQuery = ""
            }
        }
        var tapToTeleportMode by rememberSaveable { mutableStateOf(true) }
        var freezeOrder by rememberSaveable { mutableStateOf(false) }
        val listState = rememberLazyListState()
        val objectListState = rememberLazyListState()
        val uiScope = rememberCoroutineScope()

        profileOf?.let { (id, name) -> ProfileDialog(host, id, name) { profileOf = null } }
        pendingParcelBanTarget?.let { target ->
            ParcelBanDurationDialog(
                residentName = target.displayName,
                onDismiss = { pendingParcelBanTarget = null },
                onConfirm = { expiryEpochSeconds ->
                    pendingParcelBanTarget = null
                    val _ = runConnectedSessionAction(host.session) {
                        val updated = upsertParcelBanEntry(
                            existing = parcelBannedList,
                            agentId = target.agentId,
                            expiryEpochSeconds = expiryEpochSeconds,
                            name = target.entryName,
                        )
                        val _ = host.session.updateParcelAccessList(
                            isBanList = true,
                            entries = updated,
                        )
                    }
                },
            )
        }
        confirmEstateBanTarget?.let { (targetId, targetName) ->
            ConfirmDestructiveDialog(
                title = stringResource(R.string.radar_estate_ban_confirm_title),
                message = stringResource(R.string.radar_estate_ban_confirm_message, LocaleFormatters.isolateBidi(targetName)),
                confirmLabel = stringResource(R.string.radar_action_estate_ban),
                confirmTestTag = "radar_estate_ban_confirm_btn",
                dismissTestTag = "radar_estate_ban_dismiss_btn",
                onDismiss = { confirmEstateBanTarget = null },
                onConfirm = {
                    confirmEstateBanTarget = null
                    val _ = runConnectedSessionAction(host.session) {
                        host.session.updateEstateAccess(
                            flags = EstateAccessDeltaFlags.BANNED_AGENT_ADD,
                            targetId = targetId,
                        )
                    }
                },
            )
        }
        confirmRemoveFriendId?.let { (fid, fname) ->
            ThemedDialog(
                title = stringResource(R.string.social_people_remove_friend),
                onDismissRequest = { confirmRemoveFriendId = null },
                confirmButton = {
                    ThemedButton(
                        enabled = isConnected,
                        onClick = {
                            if (runConnectedSessionAction(host.session) {
                                    host.session.removeFriend(fid)
                                }
                            ) {
                                confirmRemoveFriendId = null
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = cs.error),
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) { Text(stringResource(R.string.social_people_remove)) }
                },
                dismissButton = {
                    ThemedButton(
                        onClick = { confirmRemoveFriendId = null },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        variant = ThemedButtonVariant.TEXT,
                    ) { Text(stringResource(R.string.social_info_cancel)) }
                },
            ) {
                Text(stringResource(R.string.social_people_remove_from_your_friends_list, LocaleFormatters.isolateBidi(fname)))
            }
        }
        HostTeleportPromptDispatcher(host, pendingTeleportPrompt) { pendingTeleportPrompt = null }

        val friendIdSet = remember(friends) { friends.mapTo(HashSet()) { it.id } }

        val effectiveAvatarQuery = RadarFilterSortLogic.effectiveAvatarSearchQuery(searchQuery, hideNames)
        val effectiveAvatarFilter = RadarFilterSortLogic.effectiveAvatarFilter(avatarFilter, hideLocation)
        val effectiveAvatarSort = RadarFilterSortLogic.effectiveAvatarSort(avatarSort, hideNames, hideLocation)
        val effectiveObjectSort = RadarFilterSortLogic.effectiveObjectSort(objectSort, hideLocation)
        val hasActiveAvatarFilter = effectiveAvatarQuery.isNotEmpty() || effectiveAvatarFilter != RadarAvatarFilter.ALL
        val hasActiveObjectFilter = searchQuery.isNotBlank() || objectFilter != RadarObjectFilter.ALL

        val objectQuery = remember(searchQuery, objectFilter, effectiveObjectSort, hideLocation) {
            RadarFilterSortLogic.buildObjectAreaSearchQuery(
                query = searchQuery,
                filter = objectFilter,
                sort = effectiveObjectSort,
                hideLocation = hideLocation,
            )
        }
        val displayedObjects by produceState<List<AreaSearchItem>>(
            initialValue = emptyList(),
            keys = arrayOf(
                isObjectMode,
                objectTick,
                knownNames,
                refPos,
                objectQuery,
                effectiveObjectSort,
                hideLocation,
                nearbyObjects,
                hasActiveObjectFilter,
                LocalConfiguration.current.locales.toLanguageTags(),
                Locale.getDefault(),
            ),
        ) {
            val defaultLocale = Locale.getDefault()
            value = if (!isObjectMode) {
                emptyList()
            } else if (!hasActiveObjectFilter && effectiveObjectSort == RadarObjectSort.DISTANCE) {
                RadarFilterSortLogic.sortObjectsForRadar(
                    items = nearbyObjects,
                    sort = effectiveObjectSort,
                    selfZ = refPos.z,
                    hideLocation = hideLocation,
                    locale = defaultLocale,
                )
            } else {
                withContext(Dispatchers.Default) {
                    val queried = AreaSearchEngine.search(
                        scene = host.session.scene,
                        referencePos = refPos,
                        query = objectQuery,
                        nameLookup = { host.session.knownName(it) },
                    )
                    RadarFilterSortLogic.sortObjectsForRadar(
                        items = queried,
                        sort = effectiveObjectSort,
                        selfZ = refPos.z,
                        hideLocation = hideLocation,
                        locale = defaultLocale,
                    )
                }
            }
        }

        val radarLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
        val radarDefaultLocale = Locale.getDefault()
        val filteredSortedNearby = remember(
            nearby,
            searchQuery,
            avatarFilter,
            avatarSort,
            friendIdSet,
            refPos,
            hideNames,
            hideLocation,
            radarLocaleTags,
            radarDefaultLocale,
        ) {
            RadarFilterSortLogic.filterAndSortAvatars(
                avatars = nearby,
                query = searchQuery,
                filter = avatarFilter,
                sort = avatarSort,
                friendIds = friendIdSet,
                selfX = refPos.x,
                selfY = refPos.y,
                selfZ = refPos.z,
                hideNames = hideNames,
                hideLocation = hideLocation,
                locale = radarDefaultLocale,
            )
        }

        val isOrderFrozen = freezeOrder || listHasFocus || listState.isScrollInProgress
        val displayedNearby = rememberFrozenOrderList(
            items = filteredSortedNearby,
            frozen = isOrderFrozen,
            keySelector = { it.id },
            resetKey = effectiveAvatarSort,
        )
        LaunchedEffect(effectiveAvatarQuery, effectiveAvatarFilter, effectiveAvatarSort) {
            if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
                listState.scrollToItem(0)
            }
        }
        LaunchedEffect(searchQuery, objectFilter, effectiveObjectSort) {
            if (objectListState.firstVisibleItemIndex > 0 || objectListState.firstVisibleItemScrollOffset > 0) {
                objectListState.scrollToItem(0)
            }
        }

        val selectedAvatar = remember(displayedNearby, selectedAvatarId) {
            selectedAvatarId?.let { id -> displayedNearby.firstOrNull { it.id == id } }
        }

        val radarPlot: @Composable (Modifier) -> Unit = { mod ->
            RadarPlotPanel(
                host = host,
                uiState = uiState,
                modifier = mod,
                onRadarPlotRecompose = onRadarPlotRecompose,
                nearby = nearby,
                contactSetState = contactSetState,
                avatarMarkColors = avatarMarkColors,
                isObjectMode = isObjectMode,
                refPos = refPos,
                nearbyObjects = nearbyObjects,
                mutedIds = mutedIds,
                hideNames = hideNames,
                hideLocation = hideLocation,
                decorativeMotionAllowed = decorativeMotionAllowed,
                tapToTeleportMode = tapToTeleportMode,
                onTapToTeleportModeChange = { tapToTeleportMode = it },
                listState = listState,
                objectListState = objectListState,
                uiScope = uiScope,
                friendIdSet = friendIdSet,
                displayedNearby = displayedNearby,
                selectedAvatar = selectedAvatar,
            )
        }

        val nearbyList: @Composable (Modifier, Boolean) -> Unit = { mod, isPortrait ->
            Column(mod) {
                RadarNearbyFilterHeader(
                    host = host,
                    uiState = uiState,
                    isPortrait = isPortrait,
                    nearby = nearby,
                    isObjectMode = isObjectMode,
                    refPos = refPos,
                    nearbyObjects = nearbyObjects,
                    isConnected = isConnected,
                    autoPilot = autoPilot,
                    hideNames = hideNames,
                    hideLocation = hideLocation,
                    searchQuery = searchQuery,
                    onSearchQueryChange = { searchQuery = it },
                    avatarFilter = avatarFilter,
                    onAvatarFilterChange = { avatarFilter = it },
                    avatarSort = avatarSort,
                    onAvatarSortChange = { avatarSort = it },
                    objectFilter = objectFilter,
                    onObjectFilterChange = { objectFilter = it },
                    objectSort = objectSort,
                    onObjectSortChange = { objectSort = it },
                    radarAlertsActive = radarAlertsActive,
                    freezeOrder = freezeOrder,
                    onFreezeOrderChange = { freezeOrder = it },
                    effectiveAvatarFilter = effectiveAvatarFilter,
                    effectiveAvatarSort = effectiveAvatarSort,
                    effectiveObjectSort = effectiveObjectSort,
                    hasActiveAvatarFilter = hasActiveAvatarFilter,
                    hasActiveObjectFilter = hasActiveObjectFilter,
                    displayedNearby = displayedNearby,
                    displayedObjects = displayedObjects,
                )
                if (isObjectMode) {
                    RadarObjectListSection(
                        host = host,
                        uiState = uiState,
                        refPos = refPos,
                        isConnected = isConnected,
                        activeBeacon = activeBeacon,
                        canModerateLand = canModerateLand,
                        hideLocation = hideLocation,
                        searchQuery = searchQuery,
                        onSearchQueryChange = { searchQuery = it },
                        objectFilter = objectFilter,
                        onObjectFilterChange = { objectFilter = it },
                        objectListState = objectListState,
                        hasActiveObjectFilter = hasActiveObjectFilter,
                        displayedObjects = displayedObjects,
                    )
                } else {
                    RadarAvatarListSection(
                        host = host,
                        uiState = uiState,
                        friends = friends,
                        contactSetState = contactSetState,
                        avatarMarkColors = avatarMarkColors,
                        refPos = refPos,
                        mutedIds = mutedIds,
                        isConnected = isConnected,
                        autoPilot = autoPilot,
                        activeBeacon = activeBeacon,
                        canModerateLand = canModerateLand,
                        canManageEstate = canManageEstate,
                        hideNames = hideNames,
                        hideLocation = hideLocation,
                        searchQuery = searchQuery,
                        onSearchQueryChange = { searchQuery = it },
                        avatarFilter = avatarFilter,
                        onAvatarFilterChange = { avatarFilter = it },
                        listState = listState,
                        friendIdSet = friendIdSet,
                        hasActiveAvatarFilter = hasActiveAvatarFilter,
                        displayedNearby = displayedNearby,
                        selectedAvatar = selectedAvatar,
                    )
                }
                if (!isObjectMode && conferenceSelectMode) {
                    ConferenceSelectionActionBar(
                        selectedCount = selectedConferenceIds.size,
                        onStart = {
                            val sid = runCatching {
                                host.session.startConferenceSession(selectedConferenceIds)
                            }.getOrNull()
                            if (sid != null) {
                                val title = host.session.conferenceSessions.value[sid]?.title.orEmpty()
                                conferenceSelectMode = false
                                selectedConferenceIds = emptySet()
                                host.conferenceTarget.value = sid to title
                            }
                        },
                        onCancel = {
                            conferenceSelectMode = false
                            selectedConferenceIds = emptySet()
                        },
                        barTestTag = "radar_conference_action_bar",
                        buttonTestTag = "radar_conference_start_btn",
                    )
                }
            }
        }

        BoxWithConstraints(Modifier.fillMaxSize()) {
            val availW = maxWidth
            val availH = maxHeight
            if (availW >= 600.dp) {
                Row(Modifier.fillMaxSize()) {
                    val plotSize = minOf(availH, availW * 0.45f)
                    radarPlot(Modifier.size(plotSize).align(Alignment.CenterVertically))
                    VerticalDivider(color = cs.outlineVariant)
                    nearbyList(Modifier.weight(1f).fillMaxHeight(), false)
                }
            } else {
                val isCompactHeight = availH < 460.dp
                val showPortraitPlot = portraitPlotExpanded && !isCompactHeight
                val radarTitle = stringResource(R.string.tab_radar)
                val toggleStateDesc = stringResource(
                    if (showPortraitPlot) R.string.settings_panel_state_expanded else R.string.settings_panel_state_collapsed,
                )
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (showPortraitPlot) {
                        val plotSize = minOf(availW, availH * 0.30f, 180.dp)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("radar_portrait_plot_container"),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            radarPlot(Modifier.size(plotSize))
                            ThemedIconButton(
                                onClick = { portraitPlotExpanded = false },
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .semantics { stateDescription = toggleStateDesc }
                                    .testTag("radar_portrait_plot_toggle"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ExpandLess,
                                    contentDescription = stringResource(R.string.settings_panel_collapse_cd, radarTitle),
                                )
                            }
                        }
                    } else {
                        val collapsedSelfPos = remember(refPos) { floatArrayOf(refPos.x, refPos.y, refPos.z) }
                        val collapsedNearestAvatar = remember(nearby, collapsedSelfPos) {
                            RadarAccessibility.findNearestAvatar(nearby, collapsedSelfPos)
                        }
                        val collapsedNearestObject = remember(nearbyObjects) {
                            RadarAccessibility.findNearestObject(nearbyObjects)
                        }
                        val collapsedNearestDistMeters: Float? = if (isObjectMode) {
                            collapsedNearestObject?.distanceMeters
                        } else {
                            collapsedNearestAvatar?.let { av ->
                                av.distance?.takeIf { it.isFinite() && it >= 0.0 }?.toFloat()
                                    ?: hypot((av.x - refPos.x).toDouble(), (av.y - refPos.y).toDouble()).toFloat()
                            }
                        }
                        val collapsedNearestBandLabel = collapsedNearestDistMeters?.let { dist ->
                            when (RadarAccessibility.classifyDistanceBand(dist)) {
                                RadarDistanceBand.WHISPER -> stringResource(R.string.radar_band_whisper)
                                RadarDistanceBand.CHAT -> stringResource(R.string.radar_band_chat)
                                RadarDistanceBand.SHOUT -> stringResource(R.string.radar_band_shout)
                                RadarDistanceBand.OUT_OF_RANGE -> stringResource(R.string.radar_band_far)
                            }
                        }
                        val collapsedNearestMeters = collapsedNearestDistMeters?.let {
                            RadarAccessibility.saturatingRoundedMeters(it)
                        }
                        val collapsedNearestReadoutText = if (collapsedNearestMeters != null && collapsedNearestBandLabel != null) {
                            stringResource(
                                R.string.radar_nearest_readout,
                                collapsedNearestMeters,
                                collapsedNearestBandLabel,
                            )
                        } else {
                            stringResource(R.string.radar_nearest_none)
                        }
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 2.dp)
                                .testTag("radar_portrait_collapsed_bar"),
                            shape = MaterialTheme.shapes.small,
                            color = cs.surfaceContainer,
                            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "$radarTitle · $collapsedNearestReadoutText",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("radar_nearest_readout"),
                                )
                                ThemedIconButton(
                                    onClick = { portraitPlotExpanded = true },
                                    enabled = !isCompactHeight,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .semantics { stateDescription = toggleStateDesc }
                                        .testTag("radar_portrait_plot_toggle"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.ExpandMore,
                                        contentDescription = stringResource(R.string.settings_panel_expand_cd, radarTitle),
                                    )
                                }
                            }
                        }
                    }
                    nearbyList(Modifier.weight(1f).fillMaxWidth(), true)
                }
            }
        }

        if (showAlertsSheet) {
            RadarPresenceAlertsBottomSheet(
                chatRangeEnabled = radarAlertChatRange,
                onChatRangeChange = host::setRadarAlertChatRange,
                drawDistanceEnabled = radarAlertDrawDistance,
                onDrawDistanceChange = host::setRadarAlertDrawDistance,
                regionEnabled = radarAlertRegion,
                onRegionChange = host::setRadarAlertRegion,
                localChatEnabled = radarAlertLocalChat,
                onLocalChatChange = host::setRadarAlertLocalChat,
                toastEnabled = radarAlertToast,
                onToastChange = host::setRadarAlertToast,
                soundEnabled = radarAlertSound,
                onSoundChange = host::setRadarAlertSound,
                backgroundEnabled = notifyRadarAlerts,
                onBackgroundChange = host::setNotifyRadarAlerts,
                onDismiss = { showAlertsSheet = false },
            )
        }
    }
}

@Composable
private fun RadarPlotPanel(
    host: ViewerHost,
    uiState: RadarUiState,
    modifier: Modifier,
    onRadarPlotRecompose: (() -> Unit)?,
    nearby: List<NearbyAvatar>,
    contactSetState: ContactSetState,
    avatarMarkColors: Map<UUID, MiniMapMarkColor>,
    isObjectMode: Boolean,
    refPos: Vec3,
    nearbyObjects: List<AreaSearchItem>,
    mutedIds: Set<UUID>,
    hideNames: Boolean,
    hideLocation: Boolean,
    decorativeMotionAllowed: Boolean,
    tapToTeleportMode: Boolean,
    onTapToTeleportModeChange: (Boolean) -> Unit,
    listState: LazyListState,
    objectListState: LazyListState,
    uiScope: CoroutineScope,
    friendIdSet: Set<UUID>,
    displayedNearby: List<NearbyAvatar>,
    selectedAvatar: NearbyAvatar?,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val primary = cs.primary
    val tertiary = cs.tertiary
    val outline = cs.outlineVariant
    val okColor = lp.ok
    val selfFill = cs.primary
    val mod = modifier
    with(uiState) {
        if (onRadarPlotRecompose != null) {
            onRadarPlotRecompose()
        }
        val agentPos by host.session.agentPosition.collectAsState()
        val selfPosArray = remember(agentPos) {
            agentPos?.let { floatArrayOf(it.x, it.y, it.z) }
        }
        val selfX = agentPos?.x ?: refPos.x
        val selfY = agentPos?.y ?: refPos.y
        val selfZ = agentPos?.z ?: refPos.z
        val radarSummary = remember(isObjectMode, nearby, nearbyObjects, friendIdSet, mutedIds, agentPos) {
            if (isObjectMode) {
                RadarAccessibility.summarizeRadarObjects(
                    nearbyObjects = nearbyObjects,
                    selfPosition = selfPosArray,
                )
            } else {
                RadarAccessibility.summarizeRadar(
                    nearby = nearby,
                    selfPosition = selfPosArray,
                    friendIds = friendIdSet,
                    mutedIds = mutedIds,
                )
            }
        }.asString()
        val nearestAvatar = remember(nearby, agentPos) {
            RadarAccessibility.findNearestAvatar(nearby, selfPosArray)
        }
        val nearestObject = remember(nearbyObjects) {
            RadarAccessibility.findNearestObject(nearbyObjects)
        }
        val nearestDistMeters: Float? = if (isObjectMode) {
            nearestObject?.distanceMeters
        } else {
            nearestAvatar?.let { av ->
                av.distance?.takeIf { it.isFinite() && it >= 0.0 }?.toFloat()
                    ?: hypot((av.x - selfX).toDouble(), (av.y - selfY).toDouble()).toFloat()
            }
        }
        val nearestBandLabel = nearestDistMeters?.let { dist ->
            when (RadarAccessibility.classifyDistanceBand(dist)) {
                RadarDistanceBand.WHISPER -> stringResource(R.string.radar_band_whisper)
                RadarDistanceBand.CHAT -> stringResource(R.string.radar_band_chat)
                RadarDistanceBand.SHOUT -> stringResource(R.string.radar_band_shout)
                RadarDistanceBand.OUT_OF_RANGE -> stringResource(R.string.radar_band_far)
            }
        }
        val nearestMeters = nearestDistMeters?.let {
            RadarAccessibility.saturatingRoundedMeters(it)
        }
        val nearestReadoutText = if (nearestMeters != null && nearestBandLabel != null) {
            stringResource(R.string.radar_nearest_readout, nearestMeters, nearestBandLabel)
        } else {
            stringResource(R.string.radar_nearest_none)
        }
        val reducedMotion = rememberReducedMotionEnabled()
        val pulseMotionActive = decorativeMotionAllowed && !reducedMotion
        val pulseScaleState: State<Float>?
        val pulseAlphaState: State<Float>?
        if (pulseMotionActive) {
            val infiniteTransition = rememberInfiniteTransition(label = "radar_self_pulse")
            pulseScaleState = infiniteTransition.animateFloat(
                initialValue = 1f,
                targetValue = 2.6f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 2400, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "radar_self_pulse_scale",
            )
            pulseAlphaState = infiniteTransition.animateFloat(
                initialValue = 0.65f,
                targetValue = 0f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 2400, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "radar_self_pulse_alpha",
            )
        } else {
            pulseScaleState = null
            pulseAlphaState = null
        }

        Column(mod.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!isObjectMode) {
                ThemedFlowActionRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalSpacing = 8.dp,
                    verticalSpacing = 6.dp,
                ) {
                    ThemedChip(
                        selected = tapToTeleportMode,
                        onClick = { onTapToTeleportModeChange(!tapToTeleportMode) },
                        label = {
                            Text(
                                if (tapToTeleportMode) {
                                    stringResource(R.string.social_people_tap_radar_teleport)
                                } else {
                                    stringResource(R.string.social_people_tap_radar_walk_to)
                                },
                            )
                        },
                        modifier = Modifier.testTag("radar_toggle_tap_mode"),
                    )
                }
            }
            val look = LocalLinkpointLook.current
            val radarShape = look.cardShape
            val radarSurfaceColor = look.tileSurface
            val radarBorder = look.cardBorder ?: BorderStroke(1.dp, outline)

            val legendSurfaceColor = cs.surfaceContainer
            val legendWhisperColor = remember(primary, legendSurfaceColor) {
                ColorContrast.ensureMinContrast(primary, legendSurfaceColor, ColorContrast.WCAG_AA_TEXT)
            }
            val legendChatColor = remember(okColor, legendSurfaceColor) {
                ColorContrast.ensureMinContrast(okColor, legendSurfaceColor, ColorContrast.WCAG_AA_TEXT)
            }
            val legendShoutColor = remember(tertiary, legendSurfaceColor) {
                ColorContrast.ensureMinContrast(tertiary, legendSurfaceColor, ColorContrast.WCAG_AA_TEXT)
            }

            Surface(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("radar_scope_frame"),
                shape = radarShape,
                color = radarSurfaceColor,
                border = radarBorder,
            ) {
                Box(Modifier.fillMaxSize().padding(6.dp)) {
                    RadarPlotCanvas(
                        host = host,
                        uiState = uiState,
                        radarSurfaceColor = radarSurfaceColor,
                        nearby = nearby,
                        contactSetState = contactSetState,
                        avatarMarkColors = avatarMarkColors,
                        isObjectMode = isObjectMode,
                        nearbyObjects = nearbyObjects,
                        mutedIds = mutedIds,
                        hideNames = hideNames,
                        hideLocation = hideLocation,
                        tapToTeleportMode = tapToTeleportMode,
                        listState = listState,
                        objectListState = objectListState,
                        uiScope = uiScope,
                        friendIdSet = friendIdSet,
                        displayedNearby = displayedNearby,
                        selectedAvatar = selectedAvatar,
                        selfX = selfX,
                        selfY = selfY,
                        selfZ = selfZ,
                        radarSummary = radarSummary,
                        nearestAvatar = nearestAvatar,
                        nearestObject = nearestObject,
                        pulseMotionActive = pulseMotionActive,
                        pulseScaleState = pulseScaleState,
                        pulseAlphaState = pulseAlphaState,
                    )
                    // Top-right stacked micro ring legend
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(4.dp)
                            .testTag("radar_ring_legend"),
                        shape = MaterialTheme.shapes.small,
                        color = cs.surfaceContainer.copy(alpha = 0.85f),
                        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            horizontalAlignment = Alignment.End,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            RadarRingLegendRow(
                                label = stringResource(R.string.radar_ring_whisper_label),
                                color = legendWhisperColor,
                            )
                            RadarRingLegendRow(
                                label = stringResource(R.string.radar_ring_chat_label),
                                color = legendChatColor,
                            )
                            RadarRingLegendRow(
                                label = stringResource(R.string.radar_ring_shout_label),
                                color = legendShoutColor,
                            )
                        }
                    }

                    // Bottom-left quiet nearest-target readout
                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(4.dp)
                            .testTag("radar_nearest_readout"),
                        shape = MaterialTheme.shapes.small,
                        color = cs.surfaceContainer.copy(alpha = 0.85f),
                        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
                    ) {
                        Text(
                            text = nearestReadoutText,
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }
            RadarShapeLegend(
                friendColor = okColor,
                residentColor = primary,
                blockedColor = cs.error,
                selfColor = selfFill,
            )
        }
    }
}

@Composable
private fun RadarPlotCanvas(
    host: ViewerHost,
    uiState: RadarUiState,
    radarSurfaceColor: Color,
    nearby: List<NearbyAvatar>,
    contactSetState: ContactSetState,
    avatarMarkColors: Map<UUID, MiniMapMarkColor>,
    isObjectMode: Boolean,
    nearbyObjects: List<AreaSearchItem>,
    mutedIds: Set<UUID>,
    hideNames: Boolean,
    hideLocation: Boolean,
    tapToTeleportMode: Boolean,
    listState: LazyListState,
    objectListState: LazyListState,
    uiScope: CoroutineScope,
    friendIdSet: Set<UUID>,
    displayedNearby: List<NearbyAvatar>,
    selectedAvatar: NearbyAvatar?,
    selfX: Float,
    selfY: Float,
    selfZ: Float,
    radarSummary: String,
    nearestAvatar: NearbyAvatar?,
    nearestObject: AreaSearchItem?,
    pulseMotionActive: Boolean,
    pulseScaleState: State<Float>?,
    pulseAlphaState: State<Float>?,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val navChrome = LocalLinkpointLayout.current.navChrome
    val crtEnabled = LocalCrtEffectsEnabled.current
    val primary = cs.primary
    val secondary = cs.secondary
    val tertiary = cs.tertiary
    val primaryContainer = cs.primaryContainer
    val outline = cs.outlineVariant
    val reticleStroke = lp.trackOutline
    val okColor = lp.ok
    val specularHighlight = lp.specularHighlight
    val selfFill = cs.primary
    val selfHalo = cs.background
    fun bandColorFor(band: RadarDistanceBand): Color = radarBandColor(band, cs, lp)
    with(uiState) {
        val textMeasurer = rememberTextMeasurer()
        val labelSmallTypography = MaterialTheme.typography.labelSmall
        val badgeTextStyle = remember(labelSmallTypography) {
            labelSmallTypography.copy(
                fontWeight = FontWeight.Bold,
            )
        }
        val shoutRingDashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(8f, 6f)) }
        val friendHaloPath = remember { Path() }
        val friendDiamondPath = remember { Path() }

        val whisperRingColor = remember(primary, radarSurfaceColor) {
            ColorContrast.ensureMinContrast(
                fg = primary,
                bg = radarSurfaceColor,
                minRatio = ColorContrast.WCAG_AA_CHROME,
            )
        }
        val chatRingColor = remember(okColor, radarSurfaceColor) {
            ColorContrast.ensureMinContrast(
                fg = okColor,
                bg = radarSurfaceColor,
                minRatio = ColorContrast.WCAG_AA_CHROME,
            )
        }
        val shoutRingColor = remember(tertiary, radarSurfaceColor) {
            ColorContrast.ensureMinContrast(
                fg = tertiary,
                bg = radarSurfaceColor,
                minRatio = ColorContrast.WCAG_AA_CHROME,
            )
        }
        val positiveElevColor = remember(primary, radarSurfaceColor) {
            ColorContrast.ensureMinContrast(
                fg = primary,
                bg = radarSurfaceColor,
                minRatio = ColorContrast.WCAG_AA_TEXT,
            )
        }
        val negativeElevColor = remember(cs.error, radarSurfaceColor) {
            ColorContrast.ensureMinContrast(
                fg = cs.error,
                bg = radarSurfaceColor,
                minRatio = ColorContrast.WCAG_AA_TEXT,
            )
        }
        val levelElevColor = remember(cs.onSurfaceVariant, radarSurfaceColor) {
            ColorContrast.ensureMinContrast(
                fg = cs.onSurfaceVariant,
                bg = radarSurfaceColor,
                minRatio = ColorContrast.WCAG_AA_TEXT,
            )
        }
        val positiveElevTextStyle = remember(badgeTextStyle, positiveElevColor) {
            badgeTextStyle.copy(color = positiveElevColor)
        }
        val negativeElevTextStyle = remember(badgeTextStyle, negativeElevColor) {
            badgeTextStyle.copy(color = negativeElevColor)
        }
        val levelElevTextStyle = remember(badgeTextStyle, levelElevColor) {
            badgeTextStyle.copy(color = levelElevColor)
        }
        val elevationTagCache = remember(
            textMeasurer,
            badgeTextStyle,
            positiveElevColor,
            negativeElevColor,
            levelElevColor,
        ) {
            RadarElevationTagCache<TextLayoutResult>()
        }
        val radarShape = LocalLinkpointLook.current.cardShape

        val activateRegionCenter: () -> Unit = {
            val safeZ = host.session.agentPosition.value?.z ?: 30f
            if (tapToTeleportMode) {
                val _ = runConnectedSessionAction(host.session) {
                    host.session.teleportLocal(128f, 128f, safeZ)
                }
            } else {
                host.session.startAutoPilotTo(128f, 128f, safeZ)
            }
        }
        Canvas(
            Modifier
                .fillMaxSize()
                .testTag("radar_canvas")
                .linkpointFocusable(shape = radarShape)
                .onKeyEvent { event ->
                    RadarAccessibility.handleRadarKeyEvent(
                        key = event.key,
                        type = event.type,
                        onActivate = {
                            if (isObjectMode) {
                                nearestObject?.let { obj ->
                                    selectedObjectLocalId = obj.localId
                                    val idx = nearbyObjects.indexOfFirst { it.localId == obj.localId }
                                    if (idx >= 0) uiScope.launch { objectListState.animateScrollToItem(idx) }
                                }
                            } else if (nearestAvatar != null) {
                                selectedAvatarId = nearestAvatar.id
                            } else {
                                activateRegionCenter()
                            }
                        },
                    )
                }
                .let { mod ->
                    val radarResources = LocalContext.current.resources
                    val radarSemanticsLabels = RadarAccessibility.RadarCanvasSemanticsLabels(
                        nearestObjectFallback = stringResource(R.string.social_radar_nearest_object_fallback),
                        nearestResidentFallback = stringResource(R.string.social_radar_nearest_resident_fallback),
                        formatSelectTarget = { target ->
                            radarResources.getString(R.string.social_radar_action_select_target, target)
                        },
                        teleportToCenter = stringResource(R.string.social_radar_action_teleport_center),
                        walkToCenter = stringResource(R.string.social_radar_action_walk_center),
                        objectRadarMode = stringResource(R.string.social_radar_state_object_mode),
                        tapModeTeleport = stringResource(R.string.social_radar_state_tap_teleport),
                        tapModeWalkTo = stringResource(R.string.social_radar_state_tap_walk),
                    )
                    mod.semantics(
                        properties = RadarAccessibility.buildRadarCanvasSemantics(
                            summary = radarSummary,
                            nearestAvatar = nearestAvatar,
                            nearestObject = nearestObject,
                            isObjectMode = isObjectMode,
                            tapToTeleportMode = tapToTeleportMode,
                            hideNames = hideNames,
                            onSelectNearest = { avatar -> selectedAvatarId = avatar.id },
                            onSelectNearestObject = { obj -> selectedObjectLocalId = obj.localId },
                            onActivateCenter = if (isObjectMode) null else activateRegionCenter,
                            labels = radarSemanticsLabels,
                        ),
                    )
                }
                .pointerInput(isObjectMode, nearby, nearbyObjects, selfX, selfY, tapToTeleportMode) {
                    detectTapGestures { offset ->
                        val w = size.width.toFloat()
                        val h = size.height.toFloat()
                        val hitRadiusPx = 24.dp.toPx()
                        if (isObjectMode) {
                            val hitObj = RadarAccessibility.hitTestObjectOnCanvas(
                                tapX = offset.x,
                                tapY = offset.y,
                                selfX = selfX,
                                selfY = selfY,
                                canvasWidth = w,
                                canvasHeight = h,
                                nearbyObjects = nearbyObjects,
                                hitRadiusPx = hitRadiusPx,
                            )
                            if (hitObj != null) {
                                selectedObjectLocalId = hitObj.localId
                                val idx = nearbyObjects.indexOfFirst { it.localId == hitObj.localId }
                                if (idx >= 0) {
                                    uiScope.launch { objectListState.animateScrollToItem(idx) }
                                }
                            }
                        } else {
                            val hit = RadarAccessibility.hitTestAvatarOnCanvas(
                                tapX = offset.x,
                                tapY = offset.y,
                                selfX = selfX,
                                selfY = selfY,
                                canvasWidth = w,
                                canvasHeight = h,
                                nearby = nearby,
                                hitRadiusPx = hitRadiusPx,
                            )
                            if (hit != null) {
                                selectedAvatarId = hit.id
                                val idx = displayedNearby.indexOfFirst { it.id == hit.id }
                                if (idx >= 0) {
                                    uiScope.launch { listState.animateScrollToItem(idx) }
                                }
                            } else {
                                val (rx, ry) = RadarAccessibility.polarCanvasOffsetToRegionCoords(
                                    tapX = offset.x,
                                    tapY = offset.y,
                                    selfX = selfX,
                                    selfY = selfY,
                                    canvasWidth = w,
                                    canvasHeight = h,
                                )
                                val safeZ = host.session.agentPosition.value?.z ?: 30f
                                if (tapToTeleportMode) {
                                    val _ = runConnectedSessionAction(host.session) {
                                        host.session.teleportLocal(rx, ry, safeZ)
                                    }
                                } else {
                                    host.session.startAutoPilotTo(rx, ry, safeZ)
                                }
                            }
                        }
                    }
                },
        ) {
            val scopeCenter = Offset(size.width / 2f, size.height / 2f)
            val whisperRadius = RadarAccessibility.polarRingRadiusPx(
                RadarAccessibility.WHISPER_RANGE_METERS,
                size.width,
                size.height,
            )
            val chatRadius = RadarAccessibility.polarRingRadiusPx(
                RadarAccessibility.SAY_RANGE_METERS,
                size.width,
                size.height,
            )
            val shoutRadius = RadarAccessibility.polarRingRadiusPx(
                RadarAccessibility.SHOUT_RANGE_METERS,
                size.width,
                size.height,
            )

            // Subtle background grid
            val gridStep = 28.dp.toPx().coerceAtLeast(16f)
            val gridColor = outline.copy(alpha = 0.22f)
            var gx = gridStep
            while (gx < size.width) {
                drawLine(gridColor, Offset(gx, 0f), Offset(gx, size.height), strokeWidth = 1f)
                gx += gridStep
            }
            var gy = gridStep
            while (gy < size.height) {
                drawLine(gridColor, Offset(0f, gy), Offset(size.width, gy), strokeWidth = 1f)
                gy += gridStep
            }

            // Cardinal crosshair axes centered on self
            val crosshairColor = when (navChrome) {
                NavChrome.PIP_BOY, NavChrome.STARGATE_COMMAND -> reticleStroke.copy(alpha = 0.55f)
                else -> outline.copy(alpha = 0.40f)
            }
            drawLine(
                color = crosshairColor,
                start = Offset(scopeCenter.x, 0f),
                end = Offset(scopeCenter.x, size.height),
                strokeWidth = 1f,
            )
            drawLine(
                color = crosshairColor,
                start = Offset(0f, scopeCenter.y),
                end = Offset(size.width, scopeCenter.y),
                strokeWidth = 1f,
            )

            // Design-pack tactical perimeter accents aligned to polar shoutRadius
            when (navChrome) {
                NavChrome.PIP_BOY -> {
                    for (i in 0 until 16) {
                        val angleRad = (i * 22.5) * PI / 180.0
                        val tickLen = if (i % 4 == 0) 9f else 4.5f
                        val innerR = shoutRadius - tickLen
                        val cosA = cos(angleRad).toFloat()
                        val sinA = sin(angleRad).toFloat()
                        drawLine(
                            color = if (i % 4 == 0) primary else reticleStroke,
                            start = Offset(scopeCenter.x + cosA * innerR, scopeCenter.y + sinA * innerR),
                            end = Offset(scopeCenter.x + cosA * shoutRadius, scopeCenter.y + sinA * shoutRadius),
                            strokeWidth = if (i % 4 == 0) 2f else 1.2f,
                        )
                    }
                }

                NavChrome.STARGATE_COMMAND -> {
                    for (i in 0 until 7) {
                        val angleRad = (-90.0 + i * (360.0 / 7.0)) * PI / 180.0
                        val cosA = cos(angleRad).toFloat()
                        val sinA = sin(angleRad).toFloat()
                        val outer = shoutRadius + 4f
                        val inner = shoutRadius - 8f
                        drawLine(
                            color = if (i == 0) primary else secondary,
                            start = Offset(scopeCenter.x + cosA * inner, scopeCenter.y + sinA * inner),
                            end = Offset(scopeCenter.x + cosA * outer, scopeCenter.y + sinA * outer),
                            strokeWidth = if (i == 0) 3.2f else 2.2f,
                        )
                    }
                }

                NavChrome.LIQUID_GLASS -> {
                    drawCircle(
                        color = lp.reticleHalo,
                        radius = shoutRadius,
                        center = scopeCenter,
                        style = Stroke(width = 3.5f),
                    )
                }

                NavChrome.M3_EXPRESSIVE -> {
                    drawCircle(
                        color = primaryContainer.copy(alpha = 0.10f),
                        radius = shoutRadius,
                        center = scopeCenter,
                    )
                }

                NavChrome.WINAMP_CLASSIC -> {
                    drawCircle(
                        color = primary.copy(alpha = 0.50f),
                        radius = shoutRadius,
                        center = scopeCenter,
                        style = Stroke(width = 1.5f),
                    )
                }

                NavChrome.FRUTIGER_AERO, NavChrome.MAC_AQUA -> {
                    drawCircle(
                        color = specularHighlight.copy(alpha = 0.28f),
                        radius = shoutRadius,
                        center = scopeCenter,
                        style = Stroke(width = 2.5f),
                    )
                }

                NavChrome.PSP_XMB -> {
                    drawCircle(
                        color = primary.copy(alpha = 0.35f),
                        radius = shoutRadius,
                        center = scopeCenter,
                        style = Stroke(width = 1.25f),
                    )
                }

                else -> Unit
            }

            // Three concentric self-centered polar rings: SHOUT 100m, CHAT 20m, WHISPER 10m
            drawCircle(
                color = shoutRingColor.copy(alpha = if (navChrome == NavChrome.PIP_BOY) 0.58f else 0.45f),
                radius = shoutRadius,
                center = scopeCenter,
                style = Stroke(
                    width = if (navChrome == NavChrome.M3_EXPRESSIVE) 2f else 1.4f,
                    pathEffect = shoutRingDashEffect,
                ),
            )
            drawCircle(
                color = chatRingColor.copy(alpha = 0.55f),
                radius = chatRadius,
                center = scopeCenter,
                style = Stroke(width = if (navChrome == NavChrome.M3_EXPRESSIVE) 2f else 1.5f),
            )
            drawCircle(
                color = whisperRingColor.copy(alpha = if (navChrome == NavChrome.PIP_BOY) 0.85f else 0.65f),
                radius = whisperRadius,
                center = scopeCenter,
                style = Stroke(width = if (navChrome == NavChrome.M3_EXPRESSIVE) 2.2f else 1.6f),
            )

            // Directional heading cone anchored at scope center
            val coneRadius = (chatRadius * 1.15f).coerceAtLeast(24f)
            val yawDeg = -Math.toDegrees(host.session.bodyYawRadians.toDouble()).toFloat()
            val coneAlpha = when (navChrome) {
                NavChrome.PIP_BOY -> if (crtEnabled) 0.30f else 0.22f
                NavChrome.STARGATE_COMMAND -> 0.26f
                NavChrome.LIQUID_GLASS -> 0.18f
                NavChrome.M3_EXPRESSIVE -> 0.26f
                else -> 0.22f
            }
            drawArc(
                color = primary.copy(alpha = coneAlpha),
                startAngle = yawDeg - 25f,
                sweepAngle = 50f,
                useCenter = true,
                topLeft = Offset(scopeCenter.x - coneRadius, scopeCenter.y - coneRadius),
                size = Size(coneRadius * 2f, coneRadius * 2f),
            )

            fun drawElevationTag(blipPos: Offset, zDelta: Int, isSelectedTarget: Boolean) {
                if (hideLocation) return
                if (zDelta == 0 && !isSelectedTarget) return
                val layoutResult = elevationTagCache.getOrPut(zDelta) {
                    val labelText = RadarElevationLogic.formatElevationDelta(zDelta)
                    val labelStyle = when {
                        zDelta > 0 -> positiveElevTextStyle
                        zDelta < 0 -> negativeElevTextStyle
                        else -> levelElevTextStyle
                    }
                    textMeasurer.measure(
                        text = labelText,
                        style = labelStyle,
                    )
                }
                val tx = (blipPos.x - layoutResult.size.width / 2f)
                    .coerceIn(2f, (size.width - layoutResult.size.width - 2f).coerceAtLeast(2f))
                val ty = (blipPos.y - 14f - layoutResult.size.height)
                    .coerceIn(2f, (size.height - layoutResult.size.height - 2f).coerceAtLeast(2f))
                drawText(
                    textLayoutResult = layoutResult,
                    topLeft = Offset(tx, ty),
                )
            }

            if (isObjectMode) {
                for (obj in nearbyObjects) {
                    val p = RadarAccessibility.polarCoordsToCanvasOffset(
                        targetX = obj.worldPos.x,
                        targetY = obj.worldPos.y,
                        selfX = selfX,
                        selfY = selfY,
                        canvasWidth = size.width,
                        canvasHeight = size.height,
                    )
                    val isSelectedObj = selectedObjectLocalId == obj.localId
                    val band = RadarAccessibility.classifyDistanceBand(obj.distanceMeters)
                    val blipColor = bandColorFor(band)
                    val zDelta = RadarElevationLogic.computeElevationDeltaMeters(obj.worldPos.z, selfZ)
                    if (isSelectedObj) {
                        drawCircle(
                            color = blipColor,
                            radius = 14f,
                            center = p,
                            style = Stroke(width = 2.5f),
                        )
                    }
                    // Square blip for objects
                    val haloHalf = 7.5f
                    val half = 5.5f
                    drawRect(
                        color = selfHalo,
                        topLeft = Offset(p.x - haloHalf, p.y - haloHalf),
                        size = Size(haloHalf * 2f, haloHalf * 2f),
                    )
                    drawRect(
                        color = blipColor,
                        topLeft = Offset(p.x - half, p.y - half),
                        size = Size(half * 2f, half * 2f),
                    )
                    zDelta?.let { drawElevationTag(p, it, isSelectedObj) }
                }
            } else {
                for (a in nearby) {
                    val p = RadarAccessibility.polarCoordsToCanvasOffset(
                        targetX = a.x.toFloat(),
                        targetY = a.y.toFloat(),
                        selfX = selfX,
                        selfY = selfY,
                        canvasWidth = size.width,
                        canvasHeight = size.height,
                    )
                    val isSelected = selectedAvatar?.id == a.id
                    val distM = a.distance?.toFloat()
                        ?: hypot((a.x - selfX).toDouble(), (a.y - selfY).toDouble()).toFloat()
                    val band = RadarAccessibility.classifyDistanceBand(distM)
                    val bandColor = bandColorFor(band)
                    val zDelta = RadarElevationLogic.computeElevationDeltaMeters(a.z.toFloat(), selfZ)
                    if (isSelected) {
                        drawCircle(
                            color = bandColor,
                            radius = 14f,
                            center = p,
                            style = Stroke(width = 2.5f),
                        )
                    }
                    when (RadarAccessibility.resolveMarkerKind(a.id, friendIdSet, mutedIds)) {
                        RadarMarkerKind.FRIEND -> {
                            val customArgb = avatarMarkColors[a.id]?.argb
                                ?: ContactSets.resolve(contactSetState, a.id, isBlocked = false).colorArgb
                            val tintedColor = customArgb?.let {
                                contrastSafeContactColor(
                                    colorArgb = it,
                                    surface = radarSurfaceColor,
                                    minRatio = ColorContrast.WCAG_AA_CHROME,
                                )
                            }
                            friendHaloPath.reset()
                            friendHaloPath.moveTo(p.x, p.y - 10f)
                            friendHaloPath.lineTo(p.x + 10f, p.y)
                            friendHaloPath.lineTo(p.x, p.y + 10f)
                            friendHaloPath.lineTo(p.x - 10f, p.y)
                            friendHaloPath.close()

                            friendDiamondPath.reset()
                            friendDiamondPath.moveTo(p.x, p.y - 7.5f)
                            friendDiamondPath.lineTo(p.x + 7.5f, p.y)
                            friendDiamondPath.lineTo(p.x, p.y + 7.5f)
                            friendDiamondPath.lineTo(p.x - 7.5f, p.y)
                            friendDiamondPath.close()

                            drawPath(friendHaloPath, color = selfHalo)
                            drawPath(friendDiamondPath, color = tintedColor ?: bandColor)
                            drawPath(friendDiamondPath, color = selfHalo, style = Stroke(width = 1.25f))
                        }

                        RadarMarkerKind.BLOCKED -> {
                            val haloHalf = 9f
                            val half = 7f
                            drawRect(
                                color = selfHalo,
                                topLeft = Offset(p.x - haloHalf, p.y - haloHalf),
                                size = Size(haloHalf * 2f, haloHalf * 2f),
                            )
                            drawRect(
                                color = cs.error,
                                topLeft = Offset(p.x - half, p.y - half),
                                size = Size(half * 2f, half * 2f),
                                style = Stroke(width = 2f),
                            )
                            val cross = 4.5f
                            drawLine(
                                color = cs.error,
                                start = Offset(p.x - cross, p.y - cross),
                                end = Offset(p.x + cross, p.y + cross),
                                strokeWidth = 2f,
                            )
                            drawLine(
                                color = cs.error,
                                start = Offset(p.x + cross, p.y - cross),
                                end = Offset(p.x - cross, p.y + cross),
                                strokeWidth = 2f,
                            )
                        }

                        RadarMarkerKind.RESIDENT -> {
                            val customArgb = avatarMarkColors[a.id]?.argb
                                ?: ContactSets.resolve(contactSetState, a.id, isBlocked = false).colorArgb
                            val residentDotColor = customArgb?.let {
                                contrastSafeContactColor(
                                    colorArgb = it,
                                    surface = radarSurfaceColor,
                                    minRatio = ColorContrast.WCAG_AA_CHROME,
                                )
                            } ?: bandColor
                            drawCircle(selfHalo, 9f, p)
                            drawCircle(residentDotColor, 6.5f, p)
                        }
                    }
                    zDelta?.let { drawElevationTag(p, it, isSelected) }
                }
            }

            // Centered pulsing self marker (static when LocalDecorativeMotionAllowed is false)
            if (pulseMotionActive) {
                val pulseAlpha = pulseAlphaState?.value ?: 0f
                if (pulseAlpha > 0.01f) {
                    val pulseScale = pulseScaleState?.value ?: 1f
                    drawCircle(
                        color = selfFill.copy(alpha = pulseAlpha),
                        radius = 7f * pulseScale,
                        center = scopeCenter,
                    )
                }
            }
            drawCircle(selfHalo, 9.5f, scopeCenter)
            drawCircle(selfFill, 6.5f, scopeCenter)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RadarNearbyFilterHeader(
    host: ViewerHost,
    uiState: RadarUiState,
    isPortrait: Boolean,
    nearby: List<NearbyAvatar>,
    isObjectMode: Boolean,
    refPos: Vec3,
    nearbyObjects: List<AreaSearchItem>,
    isConnected: Boolean,
    autoPilot: AutoPilotState,
    hideNames: Boolean,
    hideLocation: Boolean,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    avatarFilter: RadarAvatarFilter,
    onAvatarFilterChange: (RadarAvatarFilter) -> Unit,
    avatarSort: RadarAvatarSort,
    onAvatarSortChange: (RadarAvatarSort) -> Unit,
    objectFilter: RadarObjectFilter,
    onObjectFilterChange: (RadarObjectFilter) -> Unit,
    objectSort: RadarObjectSort,
    onObjectSortChange: (RadarObjectSort) -> Unit,
    radarAlertsActive: Boolean,
    freezeOrder: Boolean,
    onFreezeOrderChange: (Boolean) -> Unit,
    effectiveAvatarFilter: RadarAvatarFilter,
    effectiveAvatarSort: RadarAvatarSort,
    effectiveObjectSort: RadarObjectSort,
    hasActiveAvatarFilter: Boolean,
    hasActiveObjectFilter: Boolean,
    displayedNearby: List<NearbyAvatar>,
    displayedObjects: List<AreaSearchItem>,
) {
    with(uiState) {
        if (!isConnected) {
            SimulatorReconnectingBanner(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                testTag = "people_radar_reconnecting_banner",
            )
        }
        AutoPilotStatusBanner(
            autoPilot = autoPilot,
            onStop = { host.session.stopAutoPilot("Auto-Pilot stopped") },
        )

        val inChatCount = if (isObjectMode) {
            displayedObjects.count { RadarAccessibility.isInChatRange(it.distanceMeters) }
        } else {
            displayedNearby.count {
                RadarAccessibility.isInChatRange(
                    RadarFilterSortLogic.avatarDistanceMeters(it, refPos.x, refPos.y),
                )
            }
        }
        val totalObjectCount = maxOf(nearbyObjects.size, displayedObjects.size)
        val censusText = if (isObjectMode) {
            if (hasActiveObjectFilter) {
                pluralStringResource(
                    R.plurals.radar_object_census_filtered,
                    totalObjectCount,
                    displayedObjects.size,
                    totalObjectCount,
                    inChatCount,
                )
            } else {
                pluralStringResource(R.plurals.radar_object_census, displayedObjects.size, displayedObjects.size, inChatCount)
            }
        } else {
            if (hasActiveAvatarFilter) {
                pluralStringResource(
                    R.plurals.radar_avatar_census_filtered,
                    nearby.size,
                    displayedNearby.size,
                    nearby.size,
                    inChatCount,
                )
            } else {
                pluralStringResource(R.plurals.radar_avatar_census, displayedNearby.size, displayedNearby.size, inChatCount)
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = censusText,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.testTag("radar_census_header"),
            )
            val searchEnabled = isObjectMode || !hideNames
            val searchPlaceholder = when {
                isObjectMode -> stringResource(R.string.radar_search_objects_placeholder)
                hideNames -> stringResource(R.string.radar_search_avatars_hidden_placeholder)
                else -> stringResource(R.string.radar_search_avatars_placeholder)
            }
            ThemedTextField(
                value = if (searchEnabled) searchQuery else "",
                onValueChange = { if (searchEnabled) onSearchQueryChange(it) },
                enabled = searchEnabled,
                singleLine = true,
                placeholder = {
                    Text(
                        text = searchPlaceholder,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                    )
                },
                trailingIcon = {
                    if (searchEnabled && searchQuery.isNotEmpty()) {
                        ThemedIconButton(
                            onClick = { onSearchQueryChange("") },
                            modifier = Modifier.testTag("radar_search_clear"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Clear,
                                contentDescription = stringResource(R.string.radar_search_clear_cd),
                            )
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("radar_search_input"),
            )
            val chipItems: List<@Composable () -> Unit> = if (isObjectMode) {
                val activeObjectSortLabel = when (effectiveObjectSort) {
                    RadarObjectSort.DISTANCE -> stringResource(R.string.radar_sort_distance)
                    RadarObjectSort.NAME -> stringResource(R.string.radar_sort_name)
                    RadarObjectSort.ALTITUDE -> stringResource(R.string.radar_sort_altitude)
                }
                listOf(
                    {
                        ThemedChip(
                            selected = objectFilter == RadarObjectFilter.ALL,
                            onClick = { onObjectFilterChange(RadarObjectFilter.ALL) },
                            label = { Text(stringResource(R.string.radar_filter_all)) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("radar_object_filter_all"),
                        )
                    },
                    {
                        ThemedChip(
                            selected = objectFilter == RadarObjectFilter.CHAT_RANGE,
                            onClick = { onObjectFilterChange(RadarObjectFilter.CHAT_RANGE) },
                            label = { Text(stringResource(R.string.radar_filter_chat_range)) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("radar_object_filter_chat"),
                        )
                    },
                    {
                        ThemedChip(
                            selected = objectFilter == RadarObjectFilter.SCRIPTED,
                            onClick = { onObjectFilterChange(RadarObjectFilter.SCRIPTED) },
                            label = { Text(stringResource(R.string.radar_filter_scripted)) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("radar_object_filter_scripted"),
                        )
                    },
                    {
                        ThemedChip(
                            selected = objectFilter == RadarObjectFilter.LIGHTS,
                            onClick = { onObjectFilterChange(RadarObjectFilter.LIGHTS) },
                            label = { Text(stringResource(R.string.radar_filter_lights)) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("radar_object_filter_lights"),
                        )
                    },
                    {
                        ThemedChip(
                            selected = objectFilter == RadarObjectFilter.ATTACHMENTS,
                            onClick = { onObjectFilterChange(RadarObjectFilter.ATTACHMENTS) },
                            label = { Text(stringResource(R.string.radar_filter_attachments)) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("radar_object_filter_attachments"),
                        )
                    },
                    {
                        Box {
                            ThemedChip(
                                onClick = { sortMenuExpanded = true },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Sort,
                                        contentDescription = null,
                                    )
                                },
                                label = {
                                    Text(stringResource(R.string.radar_sort_chip_label, activeObjectSortLabel))
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("radar_sort_chip"),
                            )
                            ThemedDropdownMenu(
                                expanded = sortMenuExpanded,
                                onDismissRequest = { sortMenuExpanded = false },
                            ) {
                                ThemedDropdownMenuItem(
                                    text = { Text(stringResource(R.string.radar_sort_distance)) },
                                    selected = effectiveObjectSort == RadarObjectSort.DISTANCE,
                                    trailingIcon = if (effectiveObjectSort == RadarObjectSort.DISTANCE) {
                                        { Icon(Icons.Filled.Check, contentDescription = null) }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        onObjectSortChange(RadarObjectSort.DISTANCE)
                                        sortMenuExpanded = false
                                    },
                                    modifier = Modifier.testTag("radar_sort_option_distance"),
                                )
                                ThemedDropdownMenuItem(
                                    text = { Text(stringResource(R.string.radar_sort_name)) },
                                    selected = effectiveObjectSort == RadarObjectSort.NAME,
                                    trailingIcon = if (effectiveObjectSort == RadarObjectSort.NAME) {
                                        { Icon(Icons.Filled.Check, contentDescription = null) }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        onObjectSortChange(RadarObjectSort.NAME)
                                        sortMenuExpanded = false
                                    },
                                    modifier = Modifier.testTag("radar_sort_option_name"),
                                )
                                ThemedDropdownMenuItem(
                                    text = { Text(stringResource(R.string.radar_sort_altitude)) },
                                    selected = effectiveObjectSort == RadarObjectSort.ALTITUDE,
                                    enabled = !hideLocation,
                                    trailingIcon = if (effectiveObjectSort == RadarObjectSort.ALTITUDE) {
                                        { Icon(Icons.Filled.Check, contentDescription = null) }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        onObjectSortChange(RadarObjectSort.ALTITUDE)
                                        sortMenuExpanded = false
                                    },
                                    modifier = Modifier.testTag("radar_sort_option_altitude"),
                                )
                            }
                        }
                    },
                )
            } else {
                val activeAvatarSortLabel = when (effectiveAvatarSort) {
                    RadarAvatarSort.DISTANCE -> stringResource(R.string.radar_sort_distance)
                    RadarAvatarSort.NAME -> stringResource(R.string.radar_sort_name)
                    RadarAvatarSort.ALTITUDE -> stringResource(R.string.radar_sort_altitude)
                    RadarAvatarSort.FRIENDS_FIRST -> stringResource(R.string.radar_sort_friends_first)
                }
                listOf(
                    {
                        ThemedChip(
                            selected = effectiveAvatarFilter == RadarAvatarFilter.ALL,
                            onClick = { onAvatarFilterChange(RadarAvatarFilter.ALL) },
                            label = { Text(stringResource(R.string.radar_filter_all)) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("radar_filter_all"),
                        )
                    },
                    {
                        ThemedChip(
                            selected = effectiveAvatarFilter == RadarAvatarFilter.CHAT_RANGE,
                            onClick = { onAvatarFilterChange(RadarAvatarFilter.CHAT_RANGE) },
                            label = { Text(stringResource(R.string.radar_filter_chat_range)) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("radar_filter_chat"),
                        )
                    },
                    {
                        ThemedChip(
                            selected = effectiveAvatarFilter == RadarAvatarFilter.FRIENDS,
                            onClick = { onAvatarFilterChange(RadarAvatarFilter.FRIENDS) },
                            label = { Text(stringResource(R.string.radar_filter_friends)) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("radar_filter_friends"),
                        )
                    },
                    {
                        ThemedChip(
                            selected = effectiveAvatarFilter == RadarAvatarFilter.SAME_ALTITUDE,
                            enabled = !hideLocation,
                            onClick = { onAvatarFilterChange(RadarAvatarFilter.SAME_ALTITUDE) },
                            label = { Text(stringResource(R.string.radar_filter_same_altitude)) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("radar_filter_same_altitude"),
                        )
                    },
                    {
                        Box {
                            ThemedChip(
                                onClick = { sortMenuExpanded = true },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Sort,
                                        contentDescription = null,
                                    )
                                },
                                label = {
                                    Text(stringResource(R.string.radar_sort_chip_label, activeAvatarSortLabel))
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("radar_sort_chip"),
                            )
                            ThemedDropdownMenu(
                                expanded = sortMenuExpanded,
                                onDismissRequest = { sortMenuExpanded = false },
                            ) {
                                ThemedDropdownMenuItem(
                                    text = { Text(stringResource(R.string.radar_sort_distance)) },
                                    selected = effectiveAvatarSort == RadarAvatarSort.DISTANCE,
                                    trailingIcon = if (effectiveAvatarSort == RadarAvatarSort.DISTANCE) {
                                        { Icon(Icons.Filled.Check, contentDescription = null) }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        onAvatarSortChange(RadarAvatarSort.DISTANCE)
                                        sortMenuExpanded = false
                                    },
                                    modifier = Modifier.testTag("radar_sort_option_distance"),
                                )
                                ThemedDropdownMenuItem(
                                    text = { Text(stringResource(R.string.radar_sort_name)) },
                                    selected = effectiveAvatarSort == RadarAvatarSort.NAME,
                                    enabled = !hideNames,
                                    trailingIcon = if (effectiveAvatarSort == RadarAvatarSort.NAME) {
                                        { Icon(Icons.Filled.Check, contentDescription = null) }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        onAvatarSortChange(RadarAvatarSort.NAME)
                                        sortMenuExpanded = false
                                    },
                                    modifier = Modifier.testTag("radar_sort_option_name"),
                                )
                                ThemedDropdownMenuItem(
                                    text = { Text(stringResource(R.string.radar_sort_altitude)) },
                                    selected = effectiveAvatarSort == RadarAvatarSort.ALTITUDE,
                                    enabled = !hideLocation,
                                    trailingIcon = if (effectiveAvatarSort == RadarAvatarSort.ALTITUDE) {
                                        { Icon(Icons.Filled.Check, contentDescription = null) }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        onAvatarSortChange(RadarAvatarSort.ALTITUDE)
                                        sortMenuExpanded = false
                                    },
                                    modifier = Modifier.testTag("radar_sort_option_altitude"),
                                )
                                ThemedDropdownMenuItem(
                                    text = { Text(stringResource(R.string.radar_sort_friends_first)) },
                                    selected = effectiveAvatarSort == RadarAvatarSort.FRIENDS_FIRST,
                                    trailingIcon = if (effectiveAvatarSort == RadarAvatarSort.FRIENDS_FIRST) {
                                        { Icon(Icons.Filled.Check, contentDescription = null) }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        onAvatarSortChange(RadarAvatarSort.FRIENDS_FIRST)
                                        sortMenuExpanded = false
                                    },
                                    modifier = Modifier.testTag("radar_sort_option_friends_first"),
                                )
                            }
                        }
                    },
                    {
                        ThemedHudChip(
                            label = stringResource(R.string.radar_alerts_chip_label),
                            icon = Icons.Filled.Notifications,
                            checked = radarAlertsActive,
                            onClick = { showAlertsSheet = true },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("radar_alerts_chip"),
                        )
                    },
                    {
                        ThemedHudChip(
                            label = stringResource(
                                if (conferenceSelectMode) R.string.social_conference_cancel else R.string.social_conference_select,
                            ),
                            icon = Icons.Filled.Groups,
                            checked = conferenceSelectMode,
                            onClick = {
                                conferenceSelectMode = !conferenceSelectMode
                                selectedConferenceIds = emptySet()
                                if (conferenceSelectMode) {
                                    selectedAvatarId = null
                                    moderationAvatarId = null
                                }
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("radar_conference_select_toggle"),
                        )
                    },
                    {
                        ThemedChip(
                            selected = freezeOrder,
                            onClick = { onFreezeOrderChange(!freezeOrder) },
                            label = { Text(stringResource(R.string.social_radar_freeze_order)) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("radar_toggle_freeze_order"),
                        )
                    },
                )
            }
            if (isPortrait) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("radar_filter_chip_strip"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    items(chipItems.size) { index ->
                        chipItems[index]()
                    }
                }
            } else {
                ThemedFlowActionRow(
                    horizontalSpacing = 6.dp,
                    verticalSpacing = 4.dp,
                ) {
                    chipItems.forEach { it() }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.RadarObjectListSection(
    host: ViewerHost,
    uiState: RadarUiState,
    refPos: Vec3,
    isConnected: Boolean,
    activeBeacon: WorldBeacon?,
    canModerateLand: Boolean,
    hideLocation: Boolean,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    objectFilter: RadarObjectFilter,
    onObjectFilterChange: (RadarObjectFilter) -> Unit,
    objectListState: LazyListState,
    hasActiveObjectFilter: Boolean,
    displayedObjects: List<AreaSearchItem>,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val primary = cs.primary
    fun bandColorFor(band: RadarDistanceBand): Color = radarBandColor(band, cs, lp)
    with(uiState) {
        if (displayedObjects.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(16.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (hasActiveObjectFilter) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.testTag("radar_filtered_empty"),
                    ) {
                        Text(
                            text = stringResource(R.string.radar_objects_filtered_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                        ThemedButton(
                            onClick = {
                                onSearchQueryChange("")
                                onObjectFilterChange(RadarObjectFilter.ALL)
                            },
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("radar_clear_filters_button"),
                        ) {
                            Text(stringResource(R.string.radar_clear_filters))
                        }
                    }
                } else {
                    Text(
                        text = stringResource(R.string.radar_objects_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.testTag("radar_objects_empty"),
                    )
                }
            }
        } else {
            val toggleObjModLabel = stringResource(R.string.radar_toggle_moderation_action)
            LazyColumn(
                state = objectListState,
                modifier = Modifier
                    .weight(1f)
                    .testTag("radar_object_list"),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(displayedObjects, key = { it.localId }) { obj ->
                    val isSelectedObj = selectedObjectLocalId == obj.localId
                    val isObjModerationOpen = moderationObjectLocalId == obj.localId
                    val inChatRange = RadarAccessibility.isInChatRange(obj.distanceMeters)
                    val band = RadarAccessibility.classifyDistanceBand(obj.distanceMeters)
                    val bandColor = bandColorFor(band)
                    val zDelta = RadarElevationLogic.computeElevationDeltaMeters(obj.worldPos.z, refPos.z)
                    val bearing = RadarElevationLogic.computeCompassBearing(
                        obj.worldPos.x - refPos.x,
                        obj.worldPos.y - refPos.y,
                    )?.let { stringResource(it) }
                    val attrLabel = when {
                        obj.isScripted -> stringResource(R.string.radar_object_scripted)
                        obj.isLight -> stringResource(R.string.radar_object_light)
                        obj.isAttachment -> stringResource(R.string.radar_object_attachment)
                        else -> stringResource(R.string.radar_object_static)
                    }
                    val displayName = obj.name.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.radar_object_unnamed)
                    val isTrackingObj = activeBeacon?.localId == obj.localId
                    val sceneObj = host.session.scene.get(obj.localId)
                    val objOwnerId = sceneObj?.ownerId?.takeIf { it != UUID(0L, 0L) }
                    val objOwnerName = obj.ownerName
                        ?: objOwnerId?.let { host.session.knownName(it) }
                        ?: stringResource(R.string.social_people_resident_fallback)

                    ThemedCard(
                        modifier = Modifier.fillMaxWidth(),
                        border = BorderStroke(
                            width = if (isSelectedObj) 1.5.dp else 1.dp,
                            color = if (isSelectedObj) primary.copy(alpha = 0.65f) else cs.outlineVariant,
                        ),
                        contentPadding = PaddingValues(0.dp), // guardrail-allow-zero-padding: SafeListItem applies densityTokens row padding
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            SafeListItem(
                                leadingContent = {
                                    Surface(
                                        shape = MaterialTheme.shapes.small,
                                        color = bandColor.copy(alpha = 0.14f),
                                        border = BorderStroke(1.dp, bandColor.copy(alpha = 0.45f)),
                                        modifier = Modifier.size(36.dp),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = Icons.Filled.ViewInAr,
                                                contentDescription = null,
                                                tint = bandColor,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                    }
                                },
                                headlineContent = {
                                    Text(
                                        text = displayName,
                                        fontWeight = if (isSelectedObj) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        text = if (hideLocation || bearing == null) attrLabel else "$bearing · $attrLabel",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                trailingContent = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        RadarElevationBadge(
                                            deltaMeters = zDelta,
                                            hideLocation = hideLocation,
                                        )
                                        RadarDistanceChip(
                                            distanceMeters = obj.distanceMeters,
                                            inChatRange = inChatRange,
                                        )
                                    }
                                },
                                containerColor = Color.Transparent,
                                modifier = Modifier
                                    .testTag("radar_object_row_${obj.localId}")
                                    .semantics { selected = isSelectedObj }
                                    .semantics {
                                        customActions = listOf(
                                            CustomAccessibilityAction(toggleObjModLabel) {
                                                selectedObjectLocalId = obj.localId
                                                moderationObjectLocalId = if (isObjModerationOpen) null else obj.localId
                                                true
                                            },
                                        )
                                    }
                                    .audioCombinedClickable(
                                        role = Role.Button,
                                        onClick = {
                                            if (selectedObjectLocalId == obj.localId) {
                                                selectedObjectLocalId = null
                                                if (moderationObjectLocalId == obj.localId) moderationObjectLocalId = null
                                            } else {
                                                selectedObjectLocalId = obj.localId
                                            }
                                        },
                                        onLongClick = {
                                            selectedObjectLocalId = obj.localId
                                            moderationObjectLocalId = if (isObjModerationOpen) null else obj.localId
                                        },
                                    ),
                            )
                            if (isSelectedObj) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    ThemedFlowActionRow(
                                        horizontalSpacing = 6.dp,
                                        verticalSpacing = 6.dp,
                                    ) {
                                        val inspectLabel = stringResource(R.string.world_world_diagnostics_inspect)
                                        ThemedHudChip(
                                            label = inspectLabel,
                                            icon = Icons.Filled.Search,
                                            enabled = isConnected,
                                            accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                                inspectLabel,
                                                displayName,
                                                "object",
                                            ),
                                            onClick = {
                                                val _ = runConnectedSessionAction(host.session) {
                                                    host.session.inspectObject(obj.localId)
                                                }
                                            },
                                            modifier = Modifier.testTag("radar_object_inspect_${obj.localId}"),
                                        )
                                        val touchLabel = stringResource(R.string.world_area_search_action_touch)
                                        ThemedHudChip(
                                            label = touchLabel,
                                            icon = Icons.Filled.TouchApp,
                                            enabled = isConnected,
                                            accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                                touchLabel,
                                                displayName,
                                                "object",
                                            ),
                                            onClick = {
                                                val _ = runConnectedSessionAction(host.session) {
                                                    val _ = host.session.touchObject(
                                                        obj.localId,
                                                        0,
                                                        obj.worldPos,
                                                        Vec3.ZERO,
                                                        Vec3.ZERO,
                                                    )
                                                }
                                            },
                                            modifier = Modifier.testTag("radar_object_touch_${obj.localId}"),
                                        )
                                        val derenderLabel = stringResource(R.string.radar_action_derender)
                                        ThemedHudChip(
                                            label = derenderLabel,
                                            icon = Icons.Filled.VisibilityOff,
                                            enabled = obj.fullId != null,
                                            accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                                derenderLabel,
                                                displayName,
                                                "object",
                                            ),
                                            onClick = {
                                                obj.fullId?.let { id ->
                                                    val _ = host.derenderTemporary(
                                                        id = id,
                                                        name = displayName,
                                                        type = AssetBlacklistType.OBJECT,
                                                    )
                                                }
                                            },
                                            modifier = Modifier.testTag("radar_object_derender_${obj.localId}"),
                                        )
                                        val trackLabel = stringResource(R.string.radar_object_beacon)
                                        ThemedHudChip(
                                            label = trackLabel,
                                            icon = Icons.Filled.Place,
                                            checked = isTrackingObj,
                                            accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                                trackLabel,
                                                displayName,
                                                "object",
                                            ),
                                            onClick = {
                                                if (isTrackingObj) {
                                                    host.setActiveBeacon(null)
                                                } else {
                                                    host.setActiveBeacon(
                                                        WorldBeacon(
                                                            label = displayName,
                                                            position = obj.worldPos,
                                                            localId = obj.localId,
                                                        ),
                                                    )
                                                }
                                            },
                                            modifier = Modifier.testTag("radar_object_track_${obj.localId}"),
                                        )
                                        val focusLabel = stringResource(R.string.radar_object_focus)
                                        ThemedHudChip(
                                            label = focusLabel,
                                            icon = Icons.Filled.CenterFocusStrong,
                                            accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                                focusLabel,
                                                displayName,
                                                "object",
                                            ),
                                            onClick = {
                                                host.focusCameraTarget.value = CameraFocusTarget(
                                                    fallbackPosition = obj.worldPos,
                                                    localId = obj.localId,
                                                    fullId = obj.fullId,
                                                    displayName = displayName,
                                                )
                                            },
                                            modifier = Modifier.testTag("radar_object_focus_${obj.localId}"),
                                        )
                                        val modToggleLabel = stringResource(R.string.radar_action_moderation)
                                        ThemedHudChip(
                                            label = modToggleLabel,
                                            icon = Icons.Filled.Gavel,
                                            checked = isObjModerationOpen,
                                            accent = cs.error,
                                            accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                                toggleObjModLabel,
                                                displayName,
                                                "object",
                                            ),
                                            onClick = {
                                                moderationObjectLocalId = if (isObjModerationOpen) null else obj.localId
                                            },
                                            modifier = Modifier.testTag("radar_object_moderation_toggle_${obj.localId}"),
                                        )
                                    }
                                    if (isObjModerationOpen) {
                                        RadarModerationBar(
                                            headerText = stringResource(R.string.radar_moderation_object_header),
                                            permissionHint = if (!canModerateLand) {
                                                stringResource(R.string.radar_moderation_no_land_permission)
                                            } else {
                                                null
                                            },
                                            modifier = Modifier.testTag("radar_object_moderation_bar_${obj.localId}"),
                                        ) {
                                            val returnLabel = stringResource(R.string.world_confirm_return_action)
                                            ThemedHudChip(
                                                label = returnLabel,
                                                icon = Icons.AutoMirrored.Filled.Undo,
                                                accent = cs.error,
                                                enabled = isConnected && canModerateLand,
                                                accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                                    returnLabel,
                                                    displayName,
                                                    "object",
                                                ),
                                                onClick = {
                                                    val _ = runConnectedSessionAction(host.session) {
                                                        host.session.returnObject(obj.localId)
                                                    }
                                                },
                                                modifier = Modifier.testTag("radar_object_return_${obj.localId}"),
                                            )
                                            val muteOwnerLabel = stringResource(R.string.radar_action_mute_owner)
                                            ThemedHudChip(
                                                label = muteOwnerLabel,
                                                icon = Icons.AutoMirrored.Filled.VolumeOff,
                                                accent = cs.error,
                                                enabled = isConnected && objOwnerId != null,
                                                accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                                    muteOwnerLabel,
                                                    displayName,
                                                    "object",
                                                ),
                                                onClick = {
                                                    objOwnerId?.let { ownerId ->
                                                        val _ = runConnectedSessionAction(host.session) {
                                                            host.session.muteEntity(ownerId, objOwnerName, isObject = false)
                                                        }
                                                    }
                                                },
                                                modifier = Modifier.testTag("radar_object_mute_owner_${obj.localId}"),
                                            )
                                            val blockObjLabel = stringResource(R.string.chat_action_block)
                                            ThemedHudChip(
                                                label = blockObjLabel,
                                                icon = Icons.Filled.Block,
                                                accent = cs.error,
                                                enabled = isConnected && obj.fullId != null,
                                                accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                                    blockObjLabel,
                                                    displayName,
                                                    "object",
                                                ),
                                                onClick = {
                                                    obj.fullId?.let { id ->
                                                        val _ = runConnectedSessionAction(host.session) {
                                                            host.session.muteEntity(id, displayName, isObject = true)
                                                        }
                                                    }
                                                },
                                                modifier = Modifier.testTag("radar_object_block_${obj.localId}"),
                                            )
                                            val reportObjLabel = stringResource(R.string.report_abuse_title)
                                            ThemedHudChip(
                                                label = reportObjLabel,
                                                icon = Icons.Filled.Flag,
                                                accent = cs.error,
                                                accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                                    reportObjLabel,
                                                    displayName,
                                                    "object",
                                                ),
                                                onClick = {
                                                    host.openAbuseReport(
                                                        ViewerHost.AbuseReportTarget(
                                                            abuserId = objOwnerId ?: obj.fullId,
                                                            abuserName = objOwnerName,
                                                            objectId = obj.fullId,
                                                            objectName = displayName,
                                                            position = obj.worldPos,
                                                        ),
                                                    )
                                                },
                                                modifier = Modifier.testTag("radar_object_report_${obj.localId}"),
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
    }
}

@Composable
private fun ColumnScope.RadarAvatarListSection(
    host: ViewerHost,
    uiState: RadarUiState,
    friends: List<Friend>,
    contactSetState: ContactSetState,
    avatarMarkColors: Map<UUID, MiniMapMarkColor>,
    refPos: Vec3,
    mutedIds: Set<UUID>,
    isConnected: Boolean,
    autoPilot: AutoPilotState,
    activeBeacon: WorldBeacon?,
    canModerateLand: Boolean,
    canManageEstate: Boolean,
    hideNames: Boolean,
    hideLocation: Boolean,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    avatarFilter: RadarAvatarFilter,
    onAvatarFilterChange: (RadarAvatarFilter) -> Unit,
    listState: LazyListState,
    friendIdSet: Set<UUID>,
    hasActiveAvatarFilter: Boolean,
    displayedNearby: List<NearbyAvatar>,
    selectedAvatar: NearbyAvatar?,
) {
    val cs = MaterialTheme.colorScheme
    with(uiState) {
        if (hasActiveAvatarFilter && displayedNearby.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.testTag("radar_filtered_empty"),
                ) {
                    Text(
                        text = stringResource(R.string.radar_avatars_filtered_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                    ThemedButton(
                        onClick = {
                            onSearchQueryChange("")
                            onAvatarFilterChange(RadarAvatarFilter.ALL)
                        },
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("radar_clear_filters_button"),
                    ) {
                        Text(stringResource(R.string.radar_clear_filters))
                    }
                }
            }
        } else {
            val toggleAvatarModLabel = stringResource(R.string.radar_toggle_moderation_action)
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .onFocusChanged { focusState -> listHasFocus = focusState.hasFocus },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(displayedNearby, key = { it.id }) { a ->
                    RadarAvatarCard(
                        host = host,
                        uiState = uiState,
                        a = a,
                        toggleAvatarModLabel = toggleAvatarModLabel,
                        friends = friends,
                        contactSetState = contactSetState,
                        avatarMarkColors = avatarMarkColors,
                        refPos = refPos,
                        mutedIds = mutedIds,
                        isConnected = isConnected,
                        autoPilot = autoPilot,
                        activeBeacon = activeBeacon,
                        canModerateLand = canModerateLand,
                        canManageEstate = canManageEstate,
                        hideNames = hideNames,
                        hideLocation = hideLocation,
                        friendIdSet = friendIdSet,
                        selectedAvatar = selectedAvatar,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RadarAvatarCard(
    host: ViewerHost,
    uiState: RadarUiState,
    a: NearbyAvatar,
    toggleAvatarModLabel: String,
    friends: List<Friend>,
    contactSetState: ContactSetState,
    avatarMarkColors: Map<UUID, MiniMapMarkColor>,
    refPos: Vec3,
    mutedIds: Set<UUID>,
    isConnected: Boolean,
    autoPilot: AutoPilotState,
    activeBeacon: WorldBeacon?,
    canModerateLand: Boolean,
    canManageEstate: Boolean,
    hideNames: Boolean,
    hideLocation: Boolean,
    friendIdSet: Set<UUID>,
    selectedAvatar: NearbyAvatar?,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val primary = cs.primary
    fun bandColorFor(band: RadarDistanceBand): Color = radarBandColor(band, cs, lp)
    with(uiState) {
        val blocked = a.id in mutedIds
        val isFriend = friends.any { it.id == a.id }
        val resolvedSet = ContactSets.resolve(contactSetState, a.id, isBlocked = blocked)
        val isConferenceSelected = conferenceSelectMode && a.id in selectedConferenceIds
        val isSelected = if (conferenceSelectMode) isConferenceSelected else selectedAvatar?.id == a.id
        val isModerationOpen = !conferenceSelectMode && moderationAvatarId == a.id
        val isFollowingThis = (autoPilot as? AutoPilotState.Following)?.targetId == a.id
        val distMeters = a.distance?.toFloat()
            ?: hypot((a.x - refPos.x).toDouble(), (a.y - refPos.y).toDouble()).toFloat()
        val inChatRange = RadarAccessibility.isInChatRange(distMeters)
        val band = RadarAccessibility.classifyDistanceBand(distMeters)
        val bandColor = bandColorFor(band)
        val activeMarkColor = avatarMarkColors[a.id]
        val markerTint = when {
            blocked -> cs.error

            activeMarkColor != null -> rememberContrastSafeContactColor(
                colorArgb = activeMarkColor.argb,
                surface = cs.surfaceContainerHigh,
                minRatio = ColorContrast.WCAG_AA_CHROME,
            )

            resolvedSet.colorArgb != null -> rememberContrastSafeContactColor(
                colorArgb = resolvedSet.colorArgb!!,
                surface = cs.surfaceContainerHigh,
                minRatio = ColorContrast.WCAG_AA_CHROME,
            )

            else -> bandColor
        }
        val bearing = RadarElevationLogic.computeCompassBearing(
            a.x - refPos.x,
            a.y - refPos.y,
        )?.let { stringResource(it) }
        val roleLabel = when {
            blocked -> stringResource(R.string.social_people_radar_legend_blocked)
            isFriend -> stringResource(R.string.social_people_radar_legend_friend)
            else -> stringResource(R.string.social_people_radar_legend_resident)
        }
        val baseDetail = if (hideLocation || bearing == null) roleLabel else "$bearing · $roleLabel"
        val detail = if (!hideNames && resolvedSet.hasAlias && !a.name.isNullOrBlank()) {
            "${a.name} · $baseDetail"
        } else {
            baseDetail
        }
        val residentFallback = stringResource(R.string.social_people_resident_fallback)
        val residentDisplayName = if (hideNames) {
            stringResource(R.string.social_people_a_resident_fallback)
        } else {
            resolvedSet.displayName(a.name)
        }
        val markerKind = RadarAccessibility.resolveMarkerKind(a.id, friendIdSet, mutedIds)
        val avatarZDelta = RadarElevationLogic.computeElevationDeltaMeters(a.z.toFloat(), refPos.z)
        val isTrackingThis = activeBeacon?.label == residentDisplayName &&
            activeBeacon.localId == null

        ThemedCard(
            modifier = Modifier.fillMaxWidth(),
            border = BorderStroke(
                width = if (isSelected) 1.5.dp else 1.dp,
                color = when {
                    isConferenceSelected -> cs.primary
                    isSelected -> primary.copy(alpha = 0.65f)
                    else -> cs.outlineVariant
                },
            ),
            contentPadding = PaddingValues(0.dp), // guardrail-allow-zero-padding: SafeListItem applies densityTokens row padding
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                SafeListItem(
                    leadingContent = {
                        if (conferenceSelectMode) {
                            Icon(
                                imageVector = if (isConferenceSelected) {
                                    Icons.Filled.CheckCircle
                                } else {
                                    Icons.Filled.RadioButtonUnchecked
                                },
                                contentDescription = null,
                                tint = if (isConferenceSelected) cs.primary else cs.onSurfaceVariant,
                            )
                        } else {
                            Surface(
                                shape = CircleShape,
                                color = markerTint.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, markerTint.copy(alpha = 0.45f)),
                                modifier = Modifier.size(36.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    RadarMarkerIcon(
                                        kind = markerKind,
                                        color = markerTint,
                                        outlineColor = if (blocked) cs.error else cs.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    },
                    headlineContent = {
                        Text(
                            text = residentDisplayName,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    supportingContent = {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (isFriend || blocked || resolvedSet.sets.isNotEmpty()) {
                                @OptIn(ExperimentalLayoutApi::class)
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    if (isFriend) {
                                        val friendLabel = stringResource(R.string.social_people_badge_friend)
                                        ThemedStatusBadge(
                                            label = friendLabel,
                                            icon = Icons.Filled.Check,
                                            tone = StatusBadgeTone.POSITIVE,
                                            stateDescriptionText = friendLabel,
                                        )
                                    }
                                    if (blocked) {
                                        val blockedLabel = stringResource(R.string.social_people_badge_blocked)
                                        ThemedStatusBadge(
                                            label = blockedLabel,
                                            icon = Icons.Filled.Block,
                                            tone = StatusBadgeTone.ERROR,
                                            stateDescriptionText = blockedLabel,
                                        )
                                    } else {
                                        for (set in resolvedSet.sets.take(2)) {
                                            ContactSetBadge(
                                                set = set,
                                                modifier = Modifier.testTag("radar_set_badge_${a.id}_${set.id}"),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    },
                    trailingContent = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            RadarElevationBadge(
                                deltaMeters = avatarZDelta,
                                hideLocation = hideLocation,
                            )
                            RadarDistanceChip(
                                distanceMeters = distMeters,
                                inChatRange = inChatRange,
                            )
                        }
                    },
                    containerColor = Color.Transparent,
                    modifier = Modifier
                        .testTag("radar_row_${a.id}")
                        .semantics { selected = isSelected }
                        .semantics {
                            if (!conferenceSelectMode) {
                                customActions = listOf(
                                    CustomAccessibilityAction(toggleAvatarModLabel) {
                                        selectedAvatarId = a.id
                                        moderationAvatarId = if (isModerationOpen) null else a.id
                                        true
                                    },
                                )
                            }
                        }
                        .audioCombinedClickable(
                            role = Role.Button,
                            onClick = {
                                if (conferenceSelectMode) {
                                    if (a.id != host.session.selfId) {
                                        selectedConferenceIds = if (a.id in selectedConferenceIds) {
                                            selectedConferenceIds - a.id
                                        } else {
                                            selectedConferenceIds + a.id
                                        }
                                    }
                                } else if (selectedAvatarId == a.id) {
                                    selectedAvatarId = null
                                    if (moderationAvatarId == a.id) moderationAvatarId = null
                                } else {
                                    selectedAvatarId = a.id
                                }
                            },
                            onLongClick = {
                                if (!conferenceSelectMode) {
                                    selectedAvatarId = a.id
                                    moderationAvatarId = if (isModerationOpen) null else a.id
                                }
                            },
                        ),
                )
                if (!conferenceSelectMode && isSelected) {
                    var markPickerExpanded by remember(a.id) { mutableStateOf(false) }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
                            .testTag("radar_selected_action_bar"),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemedFlowActionRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalSpacing = 6.dp,
                            verticalSpacing = 6.dp,
                        ) {
                            val profileRadarLabel = stringResource(R.string.social_people_profile)
                            ThemedHudChip(
                                label = profileRadarLabel,
                                icon = Icons.Filled.Info,
                                accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                    profileRadarLabel,
                                    residentDisplayName,
                                    stringResource(R.string.social_people_resident_fallback),
                                ),
                                onClick = { profileOf = a.id to (a.name ?: "—") },
                                modifier = Modifier.testTag("radar_action_profile"),
                            )
                            val imLabel = stringResource(R.string.login_disconnect_chat_tab_im)
                            ThemedHudChip(
                                label = imLabel,
                                icon = Icons.AutoMirrored.Filled.Chat,
                                accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                    imLabel,
                                    residentDisplayName,
                                    stringResource(R.string.social_people_resident_fallback),
                                ),
                                onClick = { host.imTarget.value = a.id to (a.name ?: "—") },
                                modifier = Modifier.testTag("radar_action_im"),
                            )
                            val trackLabel = stringResource(R.string.radar_object_beacon)
                            ThemedHudChip(
                                label = trackLabel,
                                icon = Icons.Filled.Place,
                                checked = isTrackingThis,
                                accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                    trackLabel,
                                    residentDisplayName,
                                    stringResource(R.string.social_people_resident_fallback),
                                ),
                                onClick = {
                                    if (isTrackingThis) {
                                        host.setActiveBeacon(null)
                                    } else {
                                        host.setActiveBeacon(
                                            WorldBeacon(
                                                label = residentDisplayName,
                                                position = Vec3(a.x.toFloat(), a.y.toFloat(), a.z.toFloat()),
                                                localId = null,
                                            ),
                                        )
                                    }
                                },
                                modifier = Modifier.testTag("radar_action_track"),
                            )
                            val teleportLabel = stringResource(R.string.social_info_teleport)
                            ThemedHudChip(
                                label = teleportLabel,
                                icon = Icons.Filled.Place,
                                enabled = isConnected,
                                accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                    teleportLabel,
                                    residentDisplayName,
                                    stringResource(R.string.social_people_resident_fallback),
                                ),
                                onClick = {
                                    val _ = runConnectedSessionAction(host.session) {
                                        host.session.teleportToAvatar(a.id)
                                    }
                                },
                                modifier = Modifier.testTag("radar_action_teleport"),
                            )
                            val offerLabel = stringResource(R.string.social_people_offer_teleport)
                            ThemedHudChip(
                                label = offerLabel,
                                icon = Icons.AutoMirrored.Filled.Send,
                                enabled = isConnected,
                                accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                    offerLabel,
                                    residentDisplayName,
                                    stringResource(R.string.social_people_resident_fallback),
                                ),
                                onClick = {
                                    pendingTeleportPrompt = PendingTeleportPrompt(
                                        targetId = a.id,
                                        recipientName = residentDisplayName,
                                        mode = TeleportMessageMode.OFFER,
                                        isFriend = isFriend,
                                    )
                                },
                                modifier = Modifier.testTag("radar_action_offer"),
                            )
                            val requestLabel = stringResource(R.string.social_people_request)
                            ThemedHudChip(
                                label = requestLabel,
                                icon = Icons.AutoMirrored.Filled.Send,
                                enabled = isConnected,
                                accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                    requestLabel,
                                    residentDisplayName,
                                    stringResource(R.string.social_people_resident_fallback),
                                ),
                                onClick = {
                                    pendingTeleportPrompt = PendingTeleportPrompt(
                                        targetId = a.id,
                                        recipientName = residentDisplayName,
                                        mode = TeleportMessageMode.REQUEST,
                                        isFriend = isFriend,
                                    )
                                },
                                modifier = Modifier.testTag("radar_action_request"),
                            )
                            val followLabel = if (isFollowingThis) stringResource(R.string.social_people_stop) else "Follow"
                            ThemedHudChip(
                                label = followLabel,
                                icon = if (isFollowingThis) Icons.Filled.Stop else Icons.AutoMirrored.Filled.DirectionsWalk,
                                checked = isFollowingThis,
                                enabled = isConnected || isFollowingThis,
                                accent = if (isFollowingThis) cs.error else cs.primary,
                                accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                    followLabel,
                                    residentDisplayName,
                                    stringResource(R.string.social_people_resident_fallback),
                                ),
                                onClick = {
                                    if (isFollowingThis) {
                                        host.session.stopAutoPilot("Stopped following")
                                    } else {
                                        val _ = runConnectedSessionAction(host.session) {
                                            host.session.startFollowAvatar(a.id, a.name)
                                        }
                                    }
                                },
                                modifier = Modifier.testTag("radar_action_follow"),
                            )
                            val lookAtLabel = stringResource(R.string.social_people_look_at)
                            ThemedHudChip(
                                label = lookAtLabel,
                                icon = Icons.Filled.CenterFocusStrong,
                                accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                    lookAtLabel,
                                    residentDisplayName,
                                    stringResource(R.string.social_people_resident_fallback),
                                ),
                                onClick = {
                                    val sceneObj = host.session.scene.findByFullId(a.id)
                                    val lookPos = sceneObj?.position ?: Vec3(
                                        a.x.toFloat(),
                                        a.y.toFloat(),
                                        a.z.toFloat(),
                                    )
                                    host.focusCameraTarget.value = CameraFocusTarget(
                                        fallbackPosition = lookPos,
                                        localId = sceneObj?.localId,
                                        fullId = a.id,
                                        displayName = residentDisplayName,
                                    )
                                },
                                modifier = Modifier.testTag("radar_action_lookat"),
                            )
                            val walkToLabel = stringResource(R.string.social_people_walk_to)
                            ThemedHudChip(
                                label = walkToLabel,
                                icon = Icons.AutoMirrored.Filled.DirectionsWalk,
                                accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                    walkToLabel,
                                    residentDisplayName,
                                    stringResource(R.string.social_people_resident_fallback),
                                ),
                                onClick = {
                                    host.session.startAutoPilotTo(
                                        a.x.toFloat(),
                                        a.y.toFloat(),
                                        a.z.toFloat(),
                                        label = a.name ?: residentFallback,
                                    )
                                },
                                modifier = Modifier.testTag("radar_action_walk"),
                            )
                            val friendActionLabel = if (isFriend) {
                                stringResource(R.string.social_people_unfriend)
                            } else {
                                stringResource(R.string.social_profile_extras_add_friend)
                            }
                            ThemedHudChip(
                                label = friendActionLabel,
                                icon = if (isFriend) Icons.Filled.PersonRemove else Icons.Filled.PersonAdd,
                                enabled = isConnected,
                                accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                    friendActionLabel,
                                    residentDisplayName,
                                    stringResource(R.string.social_people_resident_fallback),
                                ),
                                onClick = {
                                    if (isFriend) {
                                        confirmRemoveFriendId = a.id to (a.name ?: residentFallback)
                                    } else {
                                        val _ = runConnectedSessionAction(host.session) {
                                            host.session.sendFriendRequest(a.id)
                                        }
                                    }
                                },
                                modifier = Modifier.testTag("radar_action_friend"),
                            )
                            val payRadarLabel = stringResource(R.string.social_people_pay_l)
                            ThemedHudChip(
                                label = payRadarLabel,
                                icon = Icons.Filled.AttachMoney,
                                accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                    payRadarLabel,
                                    residentDisplayName,
                                    stringResource(R.string.social_people_resident_fallback),
                                ),
                                onClick = {
                                    host.openPaymentModal(PaymentTarget.Resident(a.id, a.name ?: "—"))
                                },
                                modifier = Modifier.testTag("radar_action_pay"),
                            )
                            val modToggleLabel = stringResource(R.string.radar_action_moderation)
                            ThemedHudChip(
                                label = modToggleLabel,
                                icon = Icons.Filled.Gavel,
                                checked = isModerationOpen,
                                accent = cs.error,
                                accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                    toggleAvatarModLabel,
                                    residentDisplayName,
                                    stringResource(R.string.social_people_resident_fallback),
                                ),
                                onClick = {
                                    moderationAvatarId = if (isModerationOpen) null else a.id
                                },
                                modifier = Modifier.testTag("radar_moderation_toggle_${a.id}"),
                            )
                            val markLabel = stringResource(R.string.world_minimap_mark)
                            ThemedHudChip(
                                label = markLabel,
                                icon = Icons.Filled.Palette,
                                active = markPickerExpanded || activeMarkColor != null,
                                checked = markPickerExpanded,
                                accent = cs.primary,
                                accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                    markLabel,
                                    residentDisplayName,
                                    stringResource(R.string.social_people_resident_fallback),
                                ),
                                onClick = { markPickerExpanded = !markPickerExpanded },
                                modifier = Modifier.testTag("radar_action_mark"),
                            )
                        }
                        if (markPickerExpanded) {
                            AvatarMarkColorPickerStrip(
                                selectedColor = activeMarkColor,
                                onSelectColor = { color -> host.setAvatarMarkColor(a.id, color) },
                                onClearColor = { host.clearAvatarMarkColor(a.id) },
                                testTagPrefix = "radar_mark",
                            )
                        }

                        RadarAvatarModerationPanel(
                            host = host,
                            uiState = uiState,
                            a = a,
                            blocked = blocked,
                            isModerationOpen = isModerationOpen,
                            residentDisplayName = residentDisplayName,
                            isConnected = isConnected,
                            canModerateLand = canModerateLand,
                            canManageEstate = canManageEstate,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RadarAvatarModerationPanel(
    host: ViewerHost,
    uiState: RadarUiState,
    a: NearbyAvatar,
    blocked: Boolean,
    isModerationOpen: Boolean,
    residentDisplayName: String,
    isConnected: Boolean,
    canModerateLand: Boolean,
    canManageEstate: Boolean,
) {
    val cs = MaterialTheme.colorScheme
    val primary = cs.primary
    with(uiState) {
        if (isModerationOpen) {
            RadarModerationBar(
                headerText = stringResource(R.string.radar_moderation_avatar_header),
                permissionHint = if (!canModerateLand) {
                    stringResource(R.string.radar_moderation_no_land_permission)
                } else {
                    null
                },
                modifier = Modifier.testTag("radar_moderation_bar_${a.id}"),
            ) {
                val muteLabel = stringResource(
                    if (blocked) R.string.chat_action_unblock else R.string.voice_action_mute,
                )
                ThemedHudChip(
                    label = muteLabel,
                    icon = Icons.AutoMirrored.Filled.VolumeOff,
                    accent = if (blocked) cs.primary else cs.error,
                    checked = blocked,
                    enabled = isConnected,
                    accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                        muteLabel,
                        residentDisplayName,
                        stringResource(R.string.social_people_resident_fallback),
                    ),
                    onClick = {
                        val label = a.name.orEmpty()
                        val _ = runConnectedSessionAction(host.session) {
                            if (blocked) {
                                host.session.unmuteEntity(a.id, label)
                            } else {
                                host.session.muteEntity(a.id, label, isObject = false)
                            }
                        }
                    },
                    modifier = Modifier.testTag("radar_action_block"),
                )
                val derenderLabel = stringResource(R.string.radar_action_derender)
                ThemedHudChip(
                    label = derenderLabel,
                    icon = Icons.Filled.VisibilityOff,
                    accent = cs.error,
                    accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                        derenderLabel,
                        residentDisplayName,
                        stringResource(R.string.social_people_resident_fallback),
                    ),
                    onClick = {
                        val _ = host.derenderTemporary(
                            id = a.id,
                            name = a.name ?: "—",
                            type = AssetBlacklistType.AVATAR,
                        )
                    },
                    modifier = Modifier.testTag("radar_action_derender"),
                )
                val freezeLabel = stringResource(R.string.radar_action_freeze)
                ThemedHudChip(
                    label = freezeLabel,
                    icon = Icons.Filled.AcUnit,
                    accent = cs.error,
                    enabled = isConnected && canModerateLand,
                    accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                        freezeLabel,
                        residentDisplayName,
                        stringResource(R.string.social_people_resident_fallback),
                    ),
                    onClick = {
                        val _ = runConnectedSessionAction(host.session) {
                            host.session.sendEstateOwnerMessage("freeze", listOf(a.id.toString()))
                        }
                    },
                    modifier = Modifier.testTag("radar_action_freeze"),
                )
                val ejectLabel = stringResource(R.string.group_action_eject)
                ThemedHudChip(
                    label = ejectLabel,
                    icon = Icons.AutoMirrored.Filled.ExitToApp,
                    accent = cs.error,
                    enabled = isConnected && canModerateLand,
                    accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                        ejectLabel,
                        residentDisplayName,
                        stringResource(R.string.social_people_resident_fallback),
                    ),
                    onClick = {
                        val _ = runConnectedSessionAction(host.session) {
                            host.session.sendEstateOwnerMessage("eject", listOf(a.id.toString()))
                        }
                    },
                    modifier = Modifier.testTag("radar_action_eject"),
                )
                val banLabel = stringResource(R.string.group_action_ban)
                ThemedHudChip(
                    label = banLabel,
                    icon = Icons.Filled.Block,
                    accent = cs.error,
                    enabled = isConnected && canModerateLand,
                    accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                        banLabel,
                        residentDisplayName,
                        stringResource(R.string.social_people_resident_fallback),
                    ),
                    onClick = {
                        pendingParcelBanTarget = PendingParcelBanTarget(
                            agentId = a.id,
                            displayName = residentDisplayName,
                            entryName = a.name.orEmpty(),
                        )
                    },
                    modifier = Modifier.testTag("radar_action_ban"),
                )
                if (canManageEstate) {
                    val estateBanLabel = stringResource(R.string.radar_action_estate_ban)
                    ThemedHudChip(
                        label = estateBanLabel,
                        icon = Icons.Filled.Gavel,
                        accent = cs.error,
                        enabled = isConnected,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            estateBanLabel,
                            residentDisplayName,
                            stringResource(R.string.social_people_resident_fallback),
                        ),
                        onClick = {
                            confirmEstateBanTarget = a.id to residentDisplayName
                        },
                        modifier = Modifier.testTag("radar_action_estate_ban"),
                    )
                }
                val reportRadarLabel = stringResource(R.string.report_abuse_title)
                ThemedHudChip(
                    label = reportRadarLabel,
                    icon = Icons.Filled.Flag,
                    accent = cs.error,
                    accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                        reportRadarLabel,
                        residentDisplayName,
                        stringResource(R.string.social_people_resident_fallback),
                    ),
                    onClick = {
                        host.openAbuseReport(
                            ViewerHost.AbuseReportTarget(
                                abuserId = a.id,
                                abuserName = a.name,
                                position = Vec3(a.x.toFloat(), a.y.toFloat(), a.z.toFloat()),
                            ),
                        )
                    },
                    modifier = Modifier.testTag("radar_action_report_abuse"),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RadarPresenceAlertsBottomSheet(
    chatRangeEnabled: Boolean,
    onChatRangeChange: (Boolean) -> Unit,
    drawDistanceEnabled: Boolean,
    onDrawDistanceChange: (Boolean) -> Unit,
    regionEnabled: Boolean,
    onRegionChange: (Boolean) -> Unit,
    localChatEnabled: Boolean,
    onLocalChatChange: (Boolean) -> Unit,
    toastEnabled: Boolean,
    onToastChange: (Boolean) -> Unit,
    soundEnabled: Boolean,
    onSoundChange: (Boolean) -> Unit,
    backgroundEnabled: Boolean,
    onBackgroundChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.radar_alerts_sheet_title),
        scrollableBody = true,
        closeTestTag = "radar_alerts_sheet_close",
        modifier = Modifier.testTag("radar_alerts_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.radar_alerts_section_zones),
                style = MaterialTheme.typography.labelLarge,
                color = cs.primary,
            )
            ThemedCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(0.dp), // guardrail-allow-zero-padding: ThemedSwitchRow applies row padding with edge-to-edge dividers
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    ThemedSwitchRow(
                        title = stringResource(R.string.radar_alert_chat_range_title),
                        summary = stringResource(R.string.radar_alert_chat_range_desc),
                        checked = chatRangeEnabled,
                        onCheckedChange = onChatRangeChange,
                        modifier = Modifier.testTag("radar_alert_chat_range_switch"),
                    )
                    HorizontalDivider(color = cs.outlineVariant)
                    ThemedSwitchRow(
                        title = stringResource(R.string.radar_alert_draw_distance_title),
                        summary = stringResource(R.string.radar_alert_draw_distance_desc),
                        checked = drawDistanceEnabled,
                        onCheckedChange = onDrawDistanceChange,
                        modifier = Modifier.testTag("radar_alert_draw_distance_switch"),
                    )
                    HorizontalDivider(color = cs.outlineVariant)
                    ThemedSwitchRow(
                        title = stringResource(R.string.radar_alert_region_title),
                        summary = stringResource(R.string.radar_alert_region_desc),
                        checked = regionEnabled,
                        onCheckedChange = onRegionChange,
                        modifier = Modifier.testTag("radar_alert_region_switch"),
                    )
                }
            }

            Text(
                text = stringResource(R.string.radar_alerts_section_delivery),
                style = MaterialTheme.typography.labelLarge,
                color = cs.primary,
            )
            ThemedCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(0.dp), // guardrail-allow-zero-padding: ThemedSwitchRow applies row padding with edge-to-edge dividers
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    ThemedSwitchRow(
                        title = stringResource(R.string.radar_alert_local_chat_title),
                        checked = localChatEnabled,
                        onCheckedChange = onLocalChatChange,
                        modifier = Modifier.testTag("radar_alert_local_chat_switch"),
                    )
                    HorizontalDivider(color = cs.outlineVariant)
                    ThemedSwitchRow(
                        title = stringResource(R.string.radar_alert_toast_title),
                        checked = toastEnabled,
                        onCheckedChange = onToastChange,
                        modifier = Modifier.testTag("radar_alert_toast_switch"),
                    )
                    HorizontalDivider(color = cs.outlineVariant)
                    ThemedSwitchRow(
                        title = stringResource(R.string.radar_alert_sound_title),
                        checked = soundEnabled,
                        onCheckedChange = onSoundChange,
                        modifier = Modifier.testTag("radar_alert_sound_switch"),
                    )
                    HorizontalDivider(color = cs.outlineVariant)
                    ThemedSwitchRow(
                        title = stringResource(R.string.radar_alert_background_title),
                        summary = stringResource(R.string.radar_alert_background_desc),
                        checked = backgroundEnabled,
                        onCheckedChange = onBackgroundChange,
                        modifier = Modifier.testTag("radar_alert_background_switch"),
                    )
                }
            }
        }
    }
}

internal object RadarElevationLogic {
    private val COMPASS_POINTS = arrayOf(
        R.string.social_radar_compass_north,
        R.string.social_radar_compass_north_north_east,
        R.string.social_radar_compass_north_east,
        R.string.social_radar_compass_east_north_east,
        R.string.social_radar_compass_east,
        R.string.social_radar_compass_east_south_east,
        R.string.social_radar_compass_south_east,
        R.string.social_radar_compass_south_south_east,
        R.string.social_radar_compass_south,
        R.string.social_radar_compass_south_south_west,
        R.string.social_radar_compass_south_west,
        R.string.social_radar_compass_west_south_west,
        R.string.social_radar_compass_west,
        R.string.social_radar_compass_west_north_west,
        R.string.social_radar_compass_north_west,
        R.string.social_radar_compass_north_north_west,
    )

    /**
     * Rounded elevation delta, or null when either altitude is NaN
     * (unknown, shown as hidden by the badge). Infinite or overflowing
     * deltas saturate instead of throwing in roundToInt.
     */
    fun computeElevationDeltaMeters(targetZ: Float, selfZ: Float): Int? = RadarAccessibility.saturatingRoundedMeters(targetZ - selfZ)

    fun formatElevationDelta(deltaMeters: Int): String = when {
        deltaMeters > 0 -> "+${deltaMeters}m"
        deltaMeters < 0 -> "${deltaMeters}m"
        else -> "LEVEL"
    }

    fun computeCompassBearing(dx: Float, dy: Float): Int? {
        // Non-finite offset: no bearing, never a fabricated "N".
        if (!dx.isFinite() || !dy.isFinite()) return null
        // Same position: bearing undefined, omit it (never North).
        if (dx == 0f && dy == 0f) return null
        // In SL coordinates +Y is North and +X is East.
        val deg = (Math.toDegrees(atan2(dx.toDouble(), dy.toDouble())) + 360.0) % 360.0
        val index = ((deg + 11.25) / 22.5).toInt() % COMPASS_POINTS.size
        return COMPASS_POINTS[index]
    }
}

@Composable
internal fun RadarElevationBadge(
    deltaMeters: Int?,
    hideLocation: Boolean,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val parentSurface = LocalLinkpointLook.current.cardContrastSurface
    val label = when {
        hideLocation || deltaMeters == null -> stringResource(R.string.radar_elevation_hidden)
        deltaMeters == 0 -> stringResource(R.string.radar_elevation_level)
        else -> RadarElevationLogic.formatElevationDelta(deltaMeters)
    }
    val containerColor: Color
    val borderColor: Color
    val contentColor: Color
    when {
        hideLocation || deltaMeters == null || deltaMeters == 0 -> {
            containerColor = cs.surfaceContainerHigh
            borderColor = ColorContrast.ensureMinContrastAgainstBoth(
                fg = cs.outlineVariant,
                bg1 = parentSurface,
                bg2 = containerColor,
                minRatio = ColorContrast.WCAG_AA_CHROME,
            )
            contentColor = ColorContrast.ensureMinContrast(
                fg = cs.onSurfaceVariant,
                bg = containerColor,
                minRatio = ColorContrast.WCAG_AA_TEXT,
            )
        }

        deltaMeters > 0 -> {
            containerColor = cs.subtleContainerTint(ContainerTone.TERTIARY)
            val effectiveBg = ColorContrast.compositeOver(containerColor, parentSurface)
            borderColor = ColorContrast.ensureMinContrastAgainstBoth(
                fg = cs.outlineVariant,
                bg1 = parentSurface,
                bg2 = effectiveBg,
                minRatio = ColorContrast.WCAG_AA_CHROME,
            )
            contentColor = ColorContrast.ensureMinContrast(
                fg = cs.tertiary,
                bg = effectiveBg,
                minRatio = ColorContrast.WCAG_AA_TEXT,
            )
        }

        else -> {
            val badgeColors = AccessibleControlsDefaults.resolveStatusBadgeColors(
                tone = StatusBadgeTone.WARNING,
                surface = parentSurface,
                surfaceVariant = cs.surfaceVariant,
                onSurface = cs.onSurface,
                onSurfaceVariant = cs.onSurfaceVariant,
                primary = cs.primary,
                error = cs.error,
                ok = lp.ok,
                warn = lp.warn,
                outlineVariant = cs.outlineVariant,
                blendFraction = 0.22f,
            )
            containerColor = badgeColors.containerColor
            borderColor = badgeColors.borderColor
            contentColor = badgeColors.textTint
        }
    }
    Surface(
        modifier = modifier.testTag("radar_elevation_badge"),
        shape = MaterialTheme.shapes.small,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = contentColor,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun RadarDistanceChip(
    distanceMeters: Float,
    inChatRange: Boolean,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val parentSurface = LocalLinkpointLook.current.cardContrastSurface
    val bgColor: Color
    val borderColor: Color
    val textColor: Color
    if (inChatRange) {
        val badgeColors = AccessibleControlsDefaults.resolveStatusBadgeColors(
            tone = StatusBadgeTone.POSITIVE,
            surface = parentSurface,
            surfaceVariant = cs.surfaceVariant,
            onSurface = cs.onSurface,
            onSurfaceVariant = cs.onSurfaceVariant,
            primary = cs.primary,
            error = cs.error,
            ok = lp.ok,
            warn = lp.warn,
            outlineVariant = cs.outlineVariant,
            blendFraction = 0.14f,
        )
        bgColor = badgeColors.containerColor
        borderColor = badgeColors.borderColor
        textColor = badgeColors.textTint
    } else {
        bgColor = cs.surfaceContainerLow
        borderColor = ColorContrast.ensureMinContrastAgainstBoth(
            fg = cs.outlineVariant,
            bg1 = parentSurface,
            bg2 = bgColor,
            minRatio = ColorContrast.WCAG_AA_CHROME,
        )
        textColor = ColorContrast.ensureMinContrast(
            fg = cs.onSurface,
            bg = bgColor,
            minRatio = ColorContrast.WCAG_AA_TEXT,
        )
    }
    Surface(
        modifier = modifier.testTag("radar_distance_chip"),
        shape = MaterialTheme.shapes.small,
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Text(
            text = RadarAccessibility.displayRoundedMeters(distanceMeters)
                ?.let { "${it}m" } ?: "—",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = textColor,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun RadarMarkerIcon(
    kind: RadarMarkerKind,
    color: Color,
    outlineColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(16.dp)) {
        val c = Offset(size.width / 2f, size.height / 2f)
        val r = min(size.width, size.height) * 0.42f
        when (kind) {
            RadarMarkerKind.FRIEND -> {
                val diamond = Path().apply {
                    moveTo(c.x, c.y - r)
                    lineTo(c.x + r, c.y)
                    lineTo(c.x, c.y + r)
                    lineTo(c.x - r, c.y)
                    close()
                }
                drawPath(diamond, color = color)
            }

            RadarMarkerKind.BLOCKED -> {
                drawRect(
                    color = outlineColor,
                    topLeft = Offset(c.x - r, c.y - r),
                    size = Size(r * 2f, r * 2f),
                    style = Stroke(width = 1.75f),
                )
                val x = r * 0.6f
                drawLine(outlineColor, Offset(c.x - x, c.y - x), Offset(c.x + x, c.y + x), strokeWidth = 1.75f)
                drawLine(outlineColor, Offset(c.x + x, c.y - x), Offset(c.x - x, c.y + x), strokeWidth = 1.75f)
            }

            RadarMarkerKind.RESIDENT -> {
                drawCircle(color = color, radius = r, center = c)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RadarShapeLegend(
    friendColor: Color,
    residentColor: Color,
    blockedColor: Color,
    selfColor: Color,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val radarLegendCd = stringResource(R.string.social_radar_legend_cd)
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .testTag("radar_shape_legend")
            .semantics(mergeDescendants = true) {
                contentDescription = radarLegendCd
            },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            RadarMarkerIcon(kind = RadarMarkerKind.FRIEND, color = friendColor, outlineColor = blockedColor)
            Text(stringResource(R.string.social_people_radar_legend_friend), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            RadarMarkerIcon(kind = RadarMarkerKind.RESIDENT, color = residentColor, outlineColor = blockedColor)
            Text(stringResource(R.string.social_people_radar_legend_resident), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            RadarMarkerIcon(kind = RadarMarkerKind.BLOCKED, color = blockedColor, outlineColor = blockedColor)
            Text(stringResource(R.string.social_people_radar_legend_blocked), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Canvas(modifier = Modifier.size(14.dp)) {
                val c = Offset(size.width / 2f, size.height / 2f)
                drawCircle(color = selfColor, radius = size.minDimension * 0.42f, center = c, style = Stroke(width = 1.75f))
                drawCircle(color = selfColor, radius = size.minDimension * 0.18f, center = c)
            }
            Text(stringResource(R.string.social_people_radar_legend_you), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
        }
    }
}

@Composable
private fun RadarRingLegendRow(
    label: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1,
        )
        Canvas(modifier = Modifier.size(8.dp)) {
            drawCircle(
                color = color,
                radius = size.minDimension * 0.42f,
                style = Stroke(width = 1.5f),
            )
        }
    }
}

@Composable
private fun RadarModerationBar(
    headerText: String,
    permissionHint: String?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val barBg = cs.errorContainer.copy(alpha = 0.22f)
    val headerColor = ColorContrast.ensureMinContrast(
        fg = cs.error,
        bg = cs.surfaceContainerLow,
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = barBg,
        border = BorderStroke(1.dp, cs.error.copy(alpha = 0.45f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Gavel,
                    contentDescription = null,
                    tint = headerColor,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = headerText,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = headerColor,
                )
            }
            if (!permissionHint.isNullOrBlank()) {
                Text(
                    text = permissionHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
            ThemedFlowActionRow(
                horizontalSpacing = 6.dp,
                verticalSpacing = 6.dp,
            ) {
                content()
            }
        }
    }
}

@Composable
internal fun ConferenceSelectionActionBar(
    selectedCount: Int,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    barTestTag: String,
    buttonTestTag: String,
    modifier: Modifier = Modifier,
) {
    val canStart = selectedCount >= 2
    val startLabel = if (selectedCount > 0) {
        stringResource(R.string.social_conference_start_count, selectedCount)
    } else {
        stringResource(R.string.social_conference_start)
    }
    ThemedToolPanel(
        title = stringResource(R.string.social_conference_select),
        subtitle = stringResource(R.string.social_conference_selected_hint),
        onClose = onCancel,
        closeContentDescription = stringResource(R.string.social_conference_cancel),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag(barTestTag),
    ) {
        ThemedFlowActionRow(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalSpacing = 8.dp,
            verticalSpacing = 8.dp,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            ThemedButton(
                onClick = onCancel,
                variant = ThemedButtonVariant.TEXT,
            ) {
                Text(stringResource(R.string.social_conference_cancel))
            }
            ThemedButton(
                onClick = onStart,
                enabled = canStart,
                variant = ThemedButtonVariant.PRIMARY,
                modifier = Modifier.testTag(buttonTestTag),
            ) {
                Icon(
                    imageVector = Icons.Filled.Groups,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(startLabel)
            }
        }
    }
}
