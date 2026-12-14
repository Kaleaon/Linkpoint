package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.AttachMoney
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.AutoPilotState
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.FriendRights
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.scene.AreaSearchEngine
import app.linkpoint.core.scene.AreaSearchItem
import app.linkpoint.core.scene.AreaSearchQuery
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WorldBeacon
import app.linkpoint.core.tools.Contact
import app.linkpoint.core.tools.MapTiles
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.SubViewEntry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LocalCrtEffectsEnabled
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.AutoPilotAnnouncementHelper
import app.linkpoint.viewer.ui.components.AutoPilotAnnouncementTracker
import app.linkpoint.viewer.ui.components.LinkpointStateBlock
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.StatusBadgeTone
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedContentColumn
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSegmentedSubViewBar
import app.linkpoint.viewer.ui.components.ThemedStatusBadge
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.TransitionPoliteAnnouncer
import app.linkpoint.viewer.ui.components.linkpointFocusable
import app.linkpoint.viewer.ui.components.rememberFrozenOrderList
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** True when [friend] is online, not the local resident, and has granted map location permission. */
internal fun canLocateFriendOnMap(friend: Friend, selfId: UUID?): Boolean = friend.id != selfId && friend.online == true && (friend.rightsHas and FriendRights.MAP) != 0

internal enum class RadarMarkerKind {
    FRIEND,
    BLOCKED,
    RESIDENT,
}

internal object RadarAccessibility {
    const val EMPTY_SUMMARY = "Region radar: 0 other avatars nearby"
    const val SAY_RANGE_METERS = 20f
    const val SHOUT_RANGE_METERS = 96f
    const val REGION_SIZE_METERS = 256f

    fun resolveMarkerKind(
        avatarId: UUID,
        friendIds: Set<UUID>,
        mutedIds: Set<UUID>,
    ): RadarMarkerKind = when {
        avatarId in mutedIds -> RadarMarkerKind.BLOCKED
        avatarId in friendIds -> RadarMarkerKind.FRIEND
        else -> RadarMarkerKind.RESIDENT
    }

    private val COMPASS_DIRECTIONS = arrayOf(
        "North",
        "North-East",
        "East",
        "South-East",
        "South",
        "South-West",
        "West",
        "North-West",
    )

    /**
     * Maps Second Life horizontal offset ([dx] East, [dy] North) to an 8-point compass bearing.
     * 0° = North (+Y), 90° = East (+X), 180° = South (-Y), 270° = West (-X).
     */
    fun compassBearing(dx: Double, dy: Double): String {
        val deg = Math.toDegrees(atan2(dx, dy))
        val normalized = ((deg % 360.0) + 360.0) % 360.0
        val sector = floor((normalized + 22.5) / 45.0).toInt() % 8
        return COMPASS_DIRECTIONS[sector]
    }

    /** Convert local region coordinates ([regionX], [regionY] in 0..256) to radar canvas pixel offset. */
    fun regionCoordsToCanvasOffset(
        regionX: Float,
        regionY: Float,
        canvasWidth: Float,
        canvasHeight: Float,
    ): Offset {
        val u = (regionX / REGION_SIZE_METERS).coerceIn(0f, 1f)
        val v = 1f - (regionY / REGION_SIZE_METERS).coerceIn(0f, 1f)
        return Offset(u * canvasWidth, v * canvasHeight)
    }

    /** Convert a tap on the radar canvas ([tapX], [tapY]) to clamped region coordinates (0..256). */
    fun canvasOffsetToRegionCoords(
        tapX: Float,
        tapY: Float,
        canvasWidth: Float,
        canvasHeight: Float,
    ): Pair<Float, Float> {
        val w = canvasWidth.coerceAtLeast(1f)
        val h = canvasHeight.coerceAtLeast(1f)
        val rx = (tapX / w * REGION_SIZE_METERS).coerceIn(0f, REGION_SIZE_METERS)
        val ry = ((1f - tapY / h) * REGION_SIZE_METERS).coerceIn(0f, REGION_SIZE_METERS)
        return rx to ry
    }

    /** Find the nearest avatar dot within [hitRadiusPx] of a canvas tap, or null if none was hit. */
    fun hitTestAvatarOnCanvas(
        tapX: Float,
        tapY: Float,
        canvasWidth: Float,
        canvasHeight: Float,
        nearby: List<NearbyAvatar>,
        hitRadiusPx: Float,
    ): NearbyAvatar? {
        var best: NearbyAvatar? = null
        var bestDist = hitRadiusPx
        for (a in nearby) {
            val pos = regionCoordsToCanvasOffset(a.x.toFloat(), a.y.toFloat(), canvasWidth, canvasHeight)
            val dist = hypot((pos.x - tapX).toDouble(), (pos.y - tapY).toDouble()).toFloat()
            if (dist <= bestDist) {
                bestDist = dist
                best = a
            }
        }
        return best
    }

    fun summarizeRadar(
        nearby: List<NearbyAvatar>,
        selfPosition: FloatArray?,
        friendIds: Set<UUID> = emptySet(),
        mutedIds: Set<UUID> = emptySet(),
    ): String {
        if (nearby.isEmpty()) return EMPTY_SUMMARY

        val countLabel = if (nearby.size == 1) {
            "1 avatar nearby"
        } else {
            "${nearby.size} avatars nearby"
        }

        val roleBreakdown = buildList {
            if (friendIds.isNotEmpty()) {
                val friendCount = nearby.count { it.id in friendIds && it.id !in mutedIds }
                if (friendCount > 0) {
                    add(if (friendCount == 1) "1 friend" else "$friendCount friends")
                }
            }
            if (mutedIds.isNotEmpty()) {
                val blockedCount = nearby.count { it.id in mutedIds }
                if (blockedCount > 0) {
                    add("$blockedCount blocked")
                }
            }
        }.joinToString(", ")
        val roleSuffix = if (roleBreakdown.isNotEmpty()) ", $roleBreakdown" else ""

        val self = selfPosition?.takeIf {
            it.size >= 2 && it[0].isFinite() && it[1].isFinite()
        }

        fun effectiveDistance(avatar: NearbyAvatar): Double? {
            avatar.distance?.takeIf { it.isFinite() && it >= 0.0 }?.let { return it }
            if (self == null) return null
            val dx = (avatar.x - self[0]).toDouble()
            val dy = (avatar.y - self[1]).toDouble()
            return if (self.size >= 3 && self[2].isFinite()) {
                val dz = (avatar.z - self[2]).toDouble()
                hypot(hypot(dx, dy), dz)
            } else {
                hypot(dx, dy)
            }
        }

        val nearest = nearby.minByOrNull { effectiveDistance(it) ?: Double.MAX_VALUE }
            ?: return "Region radar: $countLabel$roleSuffix"

        val nearestDistance = effectiveDistance(nearest)
        if (self == null) {
            if (nearestDistance == null) return "Region radar: $countLabel$roleSuffix"
            val meters = nearestDistance.roundToInt()
            val unit = if (meters == 1) "meter" else "meters"
            return "Region radar: $countLabel, nearest $meters $unit$roleSuffix"
        }

        val dx = (nearest.x - self[0]).toDouble()
        val dy = (nearest.y - self[1]).toDouble()
        val meters = (nearestDistance ?: hypot(dx, dy)).roundToInt()
        val unit = if (meters == 1) "meter" else "meters"
        return if (dx == 0.0 && dy == 0.0) {
            "Region radar: $countLabel, nearest $meters $unit at current position$roleSuffix"
        } else {
            val bearing = compassBearing(dx, dy)
            "Region radar: $countLabel, nearest $meters $unit $bearing$roleSuffix"
        }
    }

    fun findNearestAvatar(nearby: List<NearbyAvatar>, selfPosition: FloatArray?): NearbyAvatar? {
        if (nearby.isEmpty()) return null
        val self = selfPosition?.takeIf {
            it.size >= 2 && it[0].isFinite() && it[1].isFinite()
        }
        return nearby.minByOrNull { avatar ->
            avatar.distance?.takeIf { it.isFinite() && it >= 0.0 }
                ?: if (self != null) {
                    hypot((avatar.x - self[0]).toDouble(), (avatar.y - self[1]).toDouble())
                } else {
                    Double.MAX_VALUE
                }
        }
    }

    fun buildRadarCanvasSemantics(
        summary: String,
        nearestAvatar: NearbyAvatar? = null,
        tapToTeleportMode: Boolean = false,
        hideNames: Boolean = false,
        onSelectNearest: ((NearbyAvatar) -> Unit)? = null,
        onActivateCenter: (() -> Unit)? = null,
    ): SemanticsPropertyReceiver.() -> Unit = {
        contentDescription = summary
        val actions = buildList {
            if (nearestAvatar != null && onSelectNearest != null) {
                val targetName = if (hideNames) {
                    "nearest resident"
                } else {
                    nearestAvatar.name?.takeIf { it.isNotBlank() } ?: "nearest resident"
                }
                add(
                    CustomAccessibilityAction("Select $targetName") {
                        onSelectNearest(nearestAvatar)
                        true
                    },
                )
            }
            if (onActivateCenter != null) {
                val centerLabel = if (tapToTeleportMode) {
                    "Teleport to region center"
                } else {
                    "Walk to region center"
                }
                add(
                    CustomAccessibilityAction(centerLabel) {
                        onActivateCenter()
                        true
                    },
                )
            }
        }
        if (actions.isNotEmpty()) {
            stateDescription = if (tapToTeleportMode) "Tap mode: Teleport" else "Tap mode: Walk To"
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
    val snapshot = AutoPilotAnnouncementHelper.snapshotForAutoPilot(autoPilot)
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
                        "Following ${autoPilot.targetName} · ${"%.1f".format(autoPilot.distanceMeters)} m"

                    is AutoPilotState.WalkingTo ->
                        "Walking to ${autoPilot.label} · ${"%.1f".format(autoPilot.distanceMeters)} m"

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

/** Four unified social sections hosted inside [PeopleHubScreen]. */
enum class PeopleHubTab(val label: String) {
    FRIENDS("Friends"),
    NEARBY("Nearby"),
    GROUPS("Groups"),
    CONTACTS("Contacts"),
}

/**
 * Unified People hub uniting Friends, Nearby (Radar), Groups, and Contacts under one navigation
 * destination (phone `Tab.PEOPLE` and wide-screen `SplitCockpitPane.PEOPLE`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeopleHubScreen(host: ViewerHost) {
    val friends by host.session.friends.collectAsState()
    val nearby by host.session.nearby.collectAsState()
    val groups by host.session.groups.collectAsState()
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

    val hubEntries = remember {
        PeopleHubTab.entries.mapIndexed { idx, tab ->
            SubViewEntry(
                id = tab.name.lowercase(),
                label = tab.label,
                shortLabel = tab.label.uppercase(),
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
                    PeopleHubTab.CONTACTS, null -> ""
                }
                "${entry.label}$countSuffix"
            },
            badgeCountProvider = { entry ->
                if (entry.id == PeopleHubTab.GROUPS.name.lowercase()) unreadNotices else 0
            },
            badgeTagProvider = { entry ->
                if (entry.id == PeopleHubTab.GROUPS.name.lowercase()) "people_tab_groups_badge" else null
            },
            testTagProvider = { entry -> "people_hub_tab_${entry.id}" },
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (selectedTab) {
                PeopleHubTab.FRIENDS -> FriendsScreen(host)
                PeopleHubTab.NEARBY -> RadarScreen(host)
                PeopleHubTab.GROUPS -> GroupsScreen(host)
                PeopleHubTab.CONTACTS -> ContactsScreen(host)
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
    val contacts by host.contacts.collectAsState()
    val mutedIds by host.session.mutedIds.collectAsState()
    var selectedFriendId by remember { mutableStateOf<UUID?>(null) }
    var conferenceSelectMode by remember { mutableStateOf(false) }
    var selectedConferenceIds by remember { mutableStateOf<Set<UUID>>(emptySet()) }
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activePeopleSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_PEOPLE] ?: "all"
    var profileOf by remember { mutableStateOf<Pair<UUID, String>?>(null) }
    var confirmRemoveFriend by remember { mutableStateOf<Friend?>(null) }
    val selectedFriend = remember(friends, selectedFriendId) {
        selectedFriendId?.let { id -> friends.firstOrNull { it.id == id } }
    }
    LaunchedEffect(friends, selectedFriendId) {
        if (selectedFriendId != null && friends.none { it.id == selectedFriendId }) {
            selectedFriendId = null
        }
    }
    profileOf?.let { (id, name) -> ProfileDialog(host, id, name) { profileOf = null } }
    confirmRemoveFriend?.let { friend ->
        ThemedDialog(
            title = stringResource(R.string.social_people_remove_friend),
            onDismissRequest = { confirmRemoveFriend = null },
            confirmButton = {
                ThemedButton(
                    enabled = isConnected,
                    onClick = {
                        if (runConnectedSessionAction(host.session) {
                                host.session.removeFriend(friend.id)
                            }
                        ) {
                            if (selectedFriendId == friend.id) selectedFriendId = null
                            confirmRemoveFriend = null
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("friend_remove_confirm_button"),
                ) {
                    Text(stringResource(R.string.social_people_remove))
                }
            },
            dismissButton = {
                ThemedButton(
                    onClick = { confirmRemoveFriend = null },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    variant = ThemedButtonVariant.TEXT,
                ) {
                    Text(stringResource(R.string.social_info_cancel))
                }
            },
        ) {
            Text(stringResource(R.string.social_people_remove_from_your_friends_list, friend.name ?: "this resident"))
        }
    }

    val friendDetailContent: @Composable (Friend, () -> Unit, Modifier) -> Unit = { f, onClose, panelModifier ->
        val cs = MaterialTheme.colorScheme
        val saved = contacts.any { it.id == f.id.toString() }
        val blocked = f.id in mutedIds
        val statusLabel = when (f.online) {
            true -> "Online"
            false -> "Offline"
            null -> "Status unknown"
        } + if (blocked) " · Blocked" else ""
        val onlineGranted = (f.rightsGiven and FriendRights.ONLINE) != 0
        val mapGranted = (f.rightsGiven and FriendRights.MAP) != 0
        val modifyGranted = (f.rightsGiven and FriendRights.MODIFY) != 0

        ThemedToolPanel(
            title = f.name ?: "—",
            subtitle = statusLabel,
            onClose = onClose,
            modifier = panelModifier
                .fillMaxWidth()
                .testTag("friend_detail_sheet"),
        ) {
            ThemedContentColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalSpacing = 10.dp,
            ) {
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
                        enabled = f.name != null,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            messageLabel,
                            f.name,
                            "resident",
                        ),
                        onClick = {
                            onClose()
                            host.imTarget.value = f.id to (f.name ?: "")
                        },
                        modifier = Modifier.testTag("friend_im_${f.id}"),
                    )
                    val offerTpLabel = stringResource(R.string.social_people_offer_teleport)
                    ThemedHudChip(
                        label = offerTpLabel,
                        icon = Icons.Filled.Place,
                        enabled = isConnected && f.id != host.session.selfId,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            offerTpLabel,
                            f.name,
                            "resident",
                        ),
                        onClick = {
                            val _ = runConnectedSessionAction(host.session) {
                                host.session.offerTeleport(f.id)
                            }
                        },
                        modifier = Modifier.testTag("friend_offer_tp_${f.id}"),
                    )
                    val requestTpLabel = stringResource(R.string.social_people_request_teleport)
                    ThemedHudChip(
                        label = requestTpLabel,
                        icon = Icons.AutoMirrored.Filled.Send,
                        enabled = isConnected && f.id != host.session.selfId,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            requestTpLabel,
                            f.name,
                            "resident",
                        ),
                        onClick = {
                            val _ = runConnectedSessionAction(host.session) {
                                host.session.requestTeleport(f.id)
                            }
                        },
                        modifier = Modifier.testTag("friend_request_tp_${f.id}"),
                    )
                    val locateOnMapLabel = stringResource(R.string.social_people_locate_on_map)
                    ThemedHudChip(
                        label = locateOnMapLabel,
                        icon = Icons.Filled.MyLocation,
                        enabled = canLocateFriendOnMap(f, host.session.selfId),
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            locateOnMapLabel,
                            f.name,
                            "resident",
                        ),
                        onClick = {
                            onClose()
                            host.locateFriendOnMap(f.id)
                        },
                        modifier = Modifier.testTag("friend_locate_map_${f.id}"),
                    )
                    val payLabel = stringResource(R.string.social_people_pay_linden)
                    ThemedHudChip(
                        label = payLabel,
                        icon = Icons.Filled.AttachMoney,
                        enabled = f.id != host.session.selfId,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            payLabel,
                            f.name,
                            "resident",
                        ),
                        onClick = { host.openPaymentModal(PaymentTarget.Resident(f.id, f.name ?: "—")) },
                        modifier = Modifier.testTag("friend_pay_${f.id}"),
                    )
                    val profileLabel = stringResource(R.string.social_people_profile)
                    ThemedHudChip(
                        label = profileLabel,
                        icon = Icons.Filled.Info,
                        enabled = f.name != null,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            profileLabel,
                            f.name,
                            "resident",
                        ),
                        onClick = { profileOf = f.id to (f.name ?: "") },
                        modifier = Modifier.testTag("friend_profile_${f.id}"),
                    )
                    val saveContactLabel = stringResource(
                        if (saved) R.string.social_people_saved_contact else R.string.social_people_save_contact,
                    )
                    ThemedHudChip(
                        label = saveContactLabel,
                        icon = Icons.Filled.PersonAdd,
                        enabled = !saved && f.name != null,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            saveContactLabel,
                            f.name,
                            "resident",
                        ),
                        onClick = {
                            val now = System.currentTimeMillis()
                            val name = f.name ?: return@ThemedHudChip
                            host.saveContact(Contact(f.id.toString(), name, savedAt = now, updatedAt = now))
                        },
                        modifier = Modifier.testTag("friend_save_contact_${f.id}"),
                    )
                    val blockLabel = stringResource(if (blocked) R.string.chat_action_unblock else R.string.chat_action_block)
                    ThemedHudChip(
                        label = blockLabel,
                        icon = Icons.Filled.Block,
                        accent = if (blocked) cs.primary else cs.error,
                        checked = blocked,
                        enabled = isConnected,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            blockLabel,
                            f.name,
                            "resident",
                        ),
                        onClick = {
                            val label = f.name.orEmpty()
                            val _ = runConnectedSessionAction(host.session) {
                                if (blocked) {
                                    host.session.unmuteEntity(f.id, label)
                                } else {
                                    host.session.muteEntity(f.id, label, isObject = false)
                                }
                            }
                        },
                        modifier = Modifier.testTag("friend_block_${f.id}"),
                    )
                    val reportFriendLabel = stringResource(R.string.report_abuse_title)
                    ThemedHudChip(
                        label = reportFriendLabel,
                        icon = Icons.Filled.Flag,
                        accent = cs.error,
                        enabled = f.id != host.session.selfId,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            reportFriendLabel,
                            f.name,
                            "resident",
                        ),
                        onClick = {
                            host.openAbuseReport(
                                ViewerHost.AbuseReportTarget(
                                    abuserId = f.id,
                                    abuserName = f.name,
                                ),
                            )
                        },
                        modifier = Modifier.testTag("friend_report_abuse_${f.id}"),
                    )
                    val removeFriendLabel = stringResource(R.string.social_people_remove_friend)
                    ThemedHudChip(
                        label = removeFriendLabel,
                        icon = Icons.Filled.PersonRemove,
                        accent = cs.error,
                        enabled = isConnected,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                            removeFriendLabel,
                            f.name,
                            "resident",
                        ),
                        onClick = { confirmRemoveFriend = f },
                        modifier = Modifier.testTag("friend_remove_${f.id}"),
                    )
                }

                HorizontalDivider(color = cs.outlineVariant)
                ThemedSectionTitle(title = stringResource(R.string.social_people_permissions))
                ThemedSwitchRow(
                    title = stringResource(R.string.social_people_see_online),
                    checked = onlineGranted,
                    enabled = isConnected,
                    onCheckedChange = {
                        val _ = runConnectedSessionAction(host.session) {
                            host.session.grantFriendRights(f.id, f.rightsGiven xor FriendRights.ONLINE)
                        }
                    },
                    modifier = Modifier.testTag("friend_right_online_${f.id}"),
                )
                ThemedSwitchRow(
                    title = stringResource(R.string.social_people_map_location),
                    checked = mapGranted,
                    enabled = isConnected,
                    onCheckedChange = {
                        val _ = runConnectedSessionAction(host.session) {
                            host.session.grantFriendRights(f.id, f.rightsGiven xor FriendRights.MAP)
                        }
                    },
                    modifier = Modifier.testTag("friend_right_map_${f.id}"),
                )
                ThemedSwitchRow(
                    title = stringResource(R.string.social_people_modify_objects),
                    checked = modifyGranted,
                    enabled = isConnected,
                    onCheckedChange = {
                        val _ = runConnectedSessionAction(host.session) {
                            host.session.grantFriendRights(f.id, f.rightsGiven xor FriendRights.MODIFY)
                        }
                    },
                    modifier = Modifier.testTag("friend_right_modify_${f.id}"),
                )
            }
        }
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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = host.session.selfName?.takeIf { it.isNotBlank() } ?: "Friends",
                        style = MaterialTheme.typography.titleSmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThemedHudChip(
                            label = stringResource(
                                if (conferenceSelectMode) R.string.social_conference_cancel else R.string.social_conference_select,
                            ),
                            icon = Icons.Filled.Groups,
                            checked = conferenceSelectMode,
                            onClick = {
                                conferenceSelectMode = !conferenceSelectMode
                                selectedConferenceIds = emptySet()
                                if (conferenceSelectMode) selectedFriendId = null
                            },
                            modifier = Modifier.testTag("friends_conference_select_toggle"),
                        )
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
                }
                HorizontalDivider(color = cs.outlineVariant)
                val filteredFriends = remember(friends, activePeopleSubView) {
                    when (activePeopleSubView) {
                        "online" -> friends.filter { it.online == true }
                        "offline" -> friends.filter { it.online != true }
                        else -> friends
                    }
                }
                if (filteredFriends.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        LinkpointStateBlock(
                            message = when (activePeopleSubView) {
                                "online" -> "No friends online right now."
                                "offline" -> "No offline friends."
                                else -> "The grid sent no friends list."
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                } else {
                    val sorted = filteredFriends.sortedWith(
                        compareByDescending<Friend> { it.online == true }.thenBy { it.name ?: "~" },
                    )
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
                            items(sorted, key = { it.id }) { f ->
                                val blocked = f.id in mutedIds
                                val isConferenceSelected = conferenceSelectMode && f.id in selectedConferenceIds
                                val isSelected = if (conferenceSelectMode) isConferenceSelected else selectedFriend?.id == f.id
                                val presenceLabel = when (f.online) {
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
                                        .clickable(role = Role.Button) {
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
                                        }
                                        .testTag("friend_row_${f.id}"),
                                    containerColor = when {
                                        isConferenceSelected -> cs.primaryContainer.copy(alpha = 0.45f)
                                        isSelected -> cs.secondaryContainer.copy(alpha = 0.35f)
                                        else -> null
                                    },
                                ) {
                                    SafeListItem(
                                        headlineContent = {
                                            Text(
                                                text = f.name ?: "—",
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        supportingContent = {
                                            @OptIn(ExperimentalLayoutApi::class)
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                ThemedStatusBadge(
                                                    label = presenceLabel,
                                                    icon = if (f.online == true) Icons.Filled.Check else null,
                                                    tone = if (f.online == true) StatusBadgeTone.POSITIVE else StatusBadgeTone.NEUTRAL,
                                                    stateDescriptionText = presenceLabel,
                                                )
                                                if (blocked) {
                                                    ThemedStatusBadge(
                                                        label = "Blocked",
                                                        icon = Icons.Filled.Block,
                                                        tone = StatusBadgeTone.ERROR,
                                                        stateDescriptionText = "Blocked",
                                                    )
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
                                                            .clip(CircleShape)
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
                                                    RadarMarkerIcon(
                                                        kind = if (blocked) RadarMarkerKind.BLOCKED else RadarMarkerKind.FRIEND,
                                                        color = when {
                                                            blocked -> cs.error
                                                            f.online == true -> LocalLinkpoint.current.ok
                                                            else -> cs.outlineVariant
                                                        },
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
                                                modifier = Modifier.testTag("friend_more_${f.id}"),
                                            )
                                        },
                                        containerColor = Color.Transparent,
                                    )
                                }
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
                ThemedBottomSheet(
                    onDismissRequest = { selectedFriendId = null },
                    sheetState = sheetState,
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
fun RadarScreen(host: ViewerHost) {
    val rawNearby by host.session.nearby.collectAsState()
    val region by host.session.region.collectAsState()
    val friends by host.session.friends.collectAsState()
    val knownNames by host.session.knownNames.collectAsState()
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeRadarSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_RADAR] ?: "avatar"
    val isObjectMode = activeRadarSubView == "object"
    val nearby = rawNearby
    var objectTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(isObjectMode) {
        if (isObjectMode) {
            while (true) {
                delay(1000)
                objectTick++
            }
        }
    }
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
    var selectedObjectLocalId by remember { mutableStateOf<Long?>(null) }
    val mutedIds by host.session.mutedIds.collectAsState()
    val sessionState by host.session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val autoPilot by host.session.autoPilot.collectAsState()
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
    val primary = cs.primary
    val secondary = cs.secondary
    val tertiary = cs.tertiary
    val primaryContainer = cs.primaryContainer
    val outline = cs.outlineVariant
    val reticleStroke = lp.trackOutline
    val okColor = lp.ok
    val specularHighlight = lp.specularHighlight
    val selfFill = cs.onBackground
    val selfHalo = cs.background
    val mapServerUrl by host.session.mapServerUrl.collectAsState()
    val terrainVersion by host.session.terrainVersion.collectAsState()

    var selectedAvatarId by remember { mutableStateOf<UUID?>(null) }
    var conferenceSelectMode by remember { mutableStateOf(false) }
    var selectedConferenceIds by remember { mutableStateOf<Set<UUID>>(emptySet()) }
    LaunchedEffect(isObjectMode) {
        if (isObjectMode) {
            conferenceSelectMode = false
            selectedConferenceIds = emptySet()
        }
    }
    var showMapBackdrop by rememberSaveable { mutableStateOf(true) }
    var tapToTeleportMode by rememberSaveable { mutableStateOf(true) }
    var freezeOrder by rememberSaveable { mutableStateOf(false) }
    var listHasFocus by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    var profileOf by remember { mutableStateOf<Pair<UUID, String>?>(null) }
    var confirmRemoveFriendId by remember { mutableStateOf<Pair<UUID, String>?>(null) }

    profileOf?.let { (id, name) -> ProfileDialog(host, id, name) { profileOf = null } }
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
            Text(stringResource(R.string.social_people_remove_from_your_friends_list, fname))
        }
    }

    val isOrderFrozen = freezeOrder || listHasFocus || listState.isScrollInProgress
    val displayedNearby = rememberFrozenOrderList(
        items = nearby,
        frozen = isOrderFrozen,
        keySelector = { it.id },
    )

    val selectedAvatar = remember(displayedNearby, selectedAvatarId) {
        selectedAvatarId?.let { id -> displayedNearby.firstOrNull { it.id == id } }
    }

    val friendIdSet = remember(friends) { friends.mapTo(HashSet()) { it.id } }
    val radarPlot: @Composable (Modifier) -> Unit = { mod ->
        val agentPosState = host.session.agentPosition.collectAsState()
        val radarSummary by remember(nearby, friendIdSet, mutedIds) {
            derivedStateOf {
                RadarAccessibility.summarizeRadar(
                    nearby = nearby,
                    selfPosition = agentPosState.value?.let { floatArrayOf(it.x, it.y, it.z) },
                    friendIds = friendIdSet,
                    mutedIds = mutedIds,
                )
            }
        }
        Column(mod.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ThemedFlowActionRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalSpacing = 8.dp,
                verticalSpacing = 6.dp,
            ) {
                ThemedChip(
                    selected = showMapBackdrop,
                    onClick = { showMapBackdrop = !showMapBackdrop },
                    label = { Text(stringResource(R.string.social_people_map_backdrop)) },
                    modifier = Modifier.testTag("radar_toggle_map_backdrop"),
                )
                ThemedChip(
                    selected = tapToTeleportMode,
                    onClick = { tapToTeleportMode = !tapToTeleportMode },
                    label = { Text(if (tapToTeleportMode) "Tap Radar: Teleport" else "Tap Radar: Walk To") },
                    modifier = Modifier.testTag("radar_toggle_tap_mode"),
                )
            }
            val look = LocalLinkpointLook.current
            val radarShape = look.cardShape
            val radarSurfaceColor = look.tileSurface
            val radarBorder = look.cardBorder ?: BorderStroke(1.dp, outline)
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
                    val r = region
                    if (showMapBackdrop && r != null && r.handle != 0L) {
                        val backdropUrl = remember(r.gridX, r.gridY, mapServerUrl) {
                            MapTiles.tileUrl(r.gridX, r.gridY, mapServerUrl)
                        }
                        if (backdropUrl != null) {
                            AsyncImage(
                                model = backdropUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            val localTerrainBitmap = remember(r.handle, terrainVersion, r.waterHeight) {
                                if (host.session.heightmap.patchCount > 0) {
                                    val size = 128
                                    val pixels = MapTiles.renderTerrainTileArgb(
                                        heights = host.session.heightmap.heights,
                                        waterHeight = r.waterHeight ?: 20f,
                                        size = size,
                                    )
                                    Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap()
                                } else {
                                    null
                                }
                            }
                            if (localTerrainBitmap != null) {
                                Image(
                                    bitmap = localTerrainBitmap,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                Box(Modifier.fillMaxSize().background(Color(MapTiles.WATER_COLOR)))
                            }
                        }
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(lp.overlayScrim.copy(alpha = if (navChrome == NavChrome.PIP_BOY) 0.54f else 0.42f)),
                        )
                    }
                    val selfPosArray = agentPosState.value?.let { floatArrayOf(it.x, it.y, it.z) }
                    val nearestAvatar = remember(nearby, selfPosArray) {
                        RadarAccessibility.findNearestAvatar(nearby, selfPosArray)
                    }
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
                                        if (nearestAvatar != null) {
                                            selectedAvatarId = nearestAvatar.id
                                        } else {
                                            activateRegionCenter()
                                        }
                                    },
                                )
                            }
                            .pointerInput(nearby, tapToTeleportMode) {
                                detectTapGestures { offset ->
                                    val w = size.width.toFloat()
                                    val h = size.height.toFloat()
                                    val hit = RadarAccessibility.hitTestAvatarOnCanvas(
                                        tapX = offset.x,
                                        tapY = offset.y,
                                        canvasWidth = w,
                                        canvasHeight = h,
                                        nearby = nearby,
                                        hitRadiusPx = 24.dp.toPx(),
                                    )
                                    if (hit != null) {
                                        selectedAvatarId = hit.id
                                    } else {
                                        val (rx, ry) = RadarAccessibility.canvasOffsetToRegionCoords(
                                            tapX = offset.x,
                                            tapY = offset.y,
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
                            .semantics(
                                properties = RadarAccessibility.buildRadarCanvasSemantics(
                                    summary = radarSummary,
                                    nearestAvatar = nearestAvatar,
                                    tapToTeleportMode = tapToTeleportMode,
                                    hideNames = hideNames,
                                    onSelectNearest = { avatar -> selectedAvatarId = avatar.id },
                                    onActivateCenter = activateRegionCenter,
                                ),
                            ),
                    ) {
                        val scopeCenter = Offset(size.width / 2f, size.height / 2f)
                        val scopeRadius = min(size.width, size.height) * 0.46f
                        val frameColor = when (navChrome) {
                            NavChrome.PIP_BOY -> reticleStroke
                            NavChrome.STARGATE_COMMAND -> reticleStroke
                            NavChrome.LIQUID_GLASS -> outline
                            NavChrome.M3_EXPRESSIVE -> reticleStroke
                            else -> outline
                        }
                        drawRect(frameColor, style = Stroke(if (navChrome == NavChrome.M3_EXPRESSIVE) 2.5f else 2f))

                        // 128m quadrant crosshairs with >= 3.0:1 clamped trackOutline
                        val crosshairColor = when (navChrome) {
                            NavChrome.PIP_BOY -> reticleStroke
                            NavChrome.STARGATE_COMMAND -> reticleStroke
                            NavChrome.LIQUID_GLASS -> outline
                            else -> reticleStroke
                        }
                        drawLine(
                            color = crosshairColor,
                            start = Offset(size.width / 2f, 0f),
                            end = Offset(size.width / 2f, size.height),
                            strokeWidth = 1f,
                        )
                        drawLine(
                            color = crosshairColor,
                            start = Offset(0f, size.height / 2f),
                            end = Offset(size.width, size.height / 2f),
                            strokeWidth = 1f,
                        )

                        // Design-pack scope reticles & tactical framing
                        when (navChrome) {
                            NavChrome.PIP_BOY -> {
                                // CRT phosphor perimeter ring & tick marks along cardinal axes
                                drawCircle(
                                    color = reticleStroke,
                                    radius = scopeRadius,
                                    center = scopeCenter,
                                    style = Stroke(width = 1.4f),
                                )
                                for (i in 0 until 16) {
                                    val angleRad = (i * 22.5) * PI / 180.0
                                    val tickLen = if (i % 4 == 0) 9f else 4.5f
                                    val innerR = scopeRadius - tickLen
                                    val cosA = cos(angleRad).toFloat()
                                    val sinA = sin(angleRad).toFloat()
                                    drawLine(
                                        color = if (i % 4 == 0) primary else reticleStroke,
                                        start = Offset(scopeCenter.x + cosA * innerR, scopeCenter.y + sinA * innerR),
                                        end = Offset(scopeCenter.x + cosA * scopeRadius, scopeCenter.y + sinA * scopeRadius),
                                        strokeWidth = if (i % 4 == 0) 2f else 1.2f,
                                    )
                                }
                                for (step in 1..7) {
                                    if (step == 4) continue
                                    val tx = size.width * (step / 8f)
                                    val ty = size.height * (step / 8f)
                                    drawLine(
                                        color = reticleStroke,
                                        start = Offset(tx, scopeCenter.y - 4f),
                                        end = Offset(tx, scopeCenter.y + 4f),
                                        strokeWidth = 1.2f,
                                    )
                                    drawLine(
                                        color = reticleStroke,
                                        start = Offset(scopeCenter.x - 4f, ty),
                                        end = Offset(scopeCenter.x + 4f, ty),
                                        strokeWidth = 1.2f,
                                    )
                                }
                            }

                            NavChrome.STARGATE_COMMAND -> {
                                // 7-chevron Stargate dial perimeter ring + angular corner brackets
                                drawCircle(
                                    color = reticleStroke,
                                    radius = scopeRadius,
                                    center = scopeCenter,
                                    style = Stroke(width = 1.75f),
                                )
                                for (i in 0 until 7) {
                                    val angleRad = (-90.0 + i * (360.0 / 7.0)) * PI / 180.0
                                    val cosA = cos(angleRad).toFloat()
                                    val sinA = sin(angleRad).toFloat()
                                    val outer = scopeRadius + 4f
                                    val inner = scopeRadius - 8f
                                    drawLine(
                                        color = if (i == 0) primary else secondary,
                                        start = Offset(scopeCenter.x + cosA * inner, scopeCenter.y + sinA * inner),
                                        end = Offset(scopeCenter.x + cosA * outer, scopeCenter.y + sinA * outer),
                                        strokeWidth = if (i == 0) 3.2f else 2.2f,
                                    )
                                }
                                val b = 14f
                                val corners = listOf(
                                    Offset(0f, 0f) to Pair(Offset(b, 0f), Offset(0f, b)),
                                    Offset(size.width, 0f) to Pair(Offset(size.width - b, 0f), Offset(size.width, b)),
                                    Offset(0f, size.height) to Pair(Offset(b, size.height), Offset(0f, size.height - b)),
                                    Offset(size.width, size.height) to Pair(Offset(size.width - b, size.height), Offset(size.width, size.height - b)),
                                )
                                corners.forEach { (corner, legs) ->
                                    drawLine(primary, corner, legs.first, strokeWidth = 2.5f)
                                    drawLine(primary, corner, legs.second, strokeWidth = 2.5f)
                                }
                            }

                            NavChrome.LIQUID_GLASS -> {
                                // Clamped outer halo ring
                                drawCircle(
                                    color = lp.reticleHalo,
                                    radius = scopeRadius,
                                    center = scopeCenter,
                                    style = Stroke(width = 3.5f),
                                )
                                drawCircle(
                                    color = outline,
                                    radius = scopeRadius,
                                    center = scopeCenter,
                                    style = Stroke(width = 1.5f),
                                )
                            }

                            NavChrome.M3_EXPRESSIVE -> {
                                // Crisp elevated tonal ring
                                drawCircle(
                                    color = primaryContainer.copy(alpha = 0.14f),
                                    radius = scopeRadius,
                                    center = scopeCenter,
                                )
                                drawCircle(
                                    color = primary.copy(alpha = 0.34f),
                                    radius = scopeRadius,
                                    center = scopeCenter,
                                    style = Stroke(width = 2f),
                                )
                            }

                            NavChrome.WINAMP_CLASSIC -> {
                                // Sunken LED oscilloscope grid lines + crisp phosphor perimeter
                                val step = 8
                                for (i in 1 until step) {
                                    val x = size.width * (i / step.toFloat())
                                    val y = size.height * (i / step.toFloat())
                                    drawLine(primary.copy(alpha = 0.14f), Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                                    drawLine(primary.copy(alpha = 0.14f), Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                                }
                                drawCircle(primary.copy(alpha = 0.55f), radius = scopeRadius, center = scopeCenter, style = Stroke(width = 1.5f))
                            }

                            NavChrome.FRUTIGER_AERO, NavChrome.MAC_AQUA -> {
                                // Glossy optical concentric glass rings
                                drawCircle(primary.copy(alpha = 0.20f), radius = scopeRadius, center = scopeCenter, style = Stroke(width = 3.5f))
                                drawCircle(specularHighlight.copy(alpha = 0.35f), radius = scopeRadius * 0.66f, center = scopeCenter, style = Stroke(width = 1.2f))
                            }

                            NavChrome.PSP_XMB -> {
                                // Luminous minimal orbital rings
                                drawCircle(primary.copy(alpha = 0.42f), radius = scopeRadius, center = scopeCenter, style = Stroke(width = 1.25f))
                                drawCircle(primary.copy(alpha = 0.22f), radius = scopeRadius * 0.5f, center = scopeCenter, style = Stroke(width = 1f))
                            }

                            else -> Unit
                        }

                        val me = agentPosState.value
                        me?.let { selfPos ->
                            val center = RadarAccessibility.regionCoordsToCanvasOffset(
                                selfPos.x,
                                selfPos.y,
                                size.width,
                                size.height,
                            )
                            val sayRadius = (RadarAccessibility.SAY_RANGE_METERS / RadarAccessibility.REGION_SIZE_METERS) * size.width
                            val shoutRadius = (RadarAccessibility.SHOUT_RANGE_METERS / RadarAccessibility.REGION_SIZE_METERS) * size.width

                            // 96m Shout ring & 20m Say ring (Lumiya radar parity)
                            drawCircle(
                                color = tertiary.copy(alpha = if (navChrome == NavChrome.PIP_BOY) 0.52f else 0.42f),
                                radius = shoutRadius,
                                center = center,
                                style = Stroke(
                                    width = if (navChrome == NavChrome.M3_EXPRESSIVE) 2f else 1.5f,
                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)),
                                ),
                            )
                            if (navChrome == NavChrome.LIQUID_GLASS) {
                                drawCircle(
                                    color = primary.copy(alpha = 0.16f),
                                    radius = sayRadius,
                                    center = center,
                                    style = Stroke(width = 6f),
                                )
                            } else if (navChrome == NavChrome.M3_EXPRESSIVE) {
                                drawCircle(
                                    color = primaryContainer.copy(alpha = 0.18f),
                                    radius = sayRadius,
                                    center = center,
                                )
                            }
                            drawCircle(
                                color = primary.copy(alpha = if (navChrome == NavChrome.PIP_BOY) 0.85f else 0.65f),
                                radius = sayRadius,
                                center = center,
                                style = Stroke(width = if (navChrome == NavChrome.M3_EXPRESSIVE) 2.4f else 1.75f),
                            )

                            // Directional heading cone (50° FOV wedge oriented by bodyYawRadians)
                            val coneRadius = (sayRadius * 1.45f).coerceAtLeast(24f)
                            val yawDeg = -Math.toDegrees(host.session.bodyYawRadians.toDouble()).toFloat()
                            val coneAlpha = when (navChrome) {
                                NavChrome.PIP_BOY -> if (crtEnabled) 0.34f else 0.26f
                                NavChrome.STARGATE_COMMAND -> 0.30f
                                NavChrome.LIQUID_GLASS -> 0.22f
                                NavChrome.M3_EXPRESSIVE -> 0.32f
                                else -> 0.26f
                            }
                            drawArc(
                                color = primary.copy(alpha = coneAlpha),
                                startAngle = yawDeg - 25f,
                                sweepAngle = 50f,
                                useCenter = true,
                                topLeft = Offset(center.x - coneRadius, center.y - coneRadius),
                                size = Size(coneRadius * 2f, coneRadius * 2f),
                            )
                            if (navChrome == NavChrome.PIP_BOY || navChrome == NavChrome.STARGATE_COMMAND) {
                                // Crisp phosphor/tactical sweep arc rim + leading vector ray
                                drawArc(
                                    color = primary.copy(alpha = 0.82f),
                                    startAngle = yawDeg - 25f,
                                    sweepAngle = 50f,
                                    useCenter = false,
                                    topLeft = Offset(center.x - coneRadius, center.y - coneRadius),
                                    size = Size(coneRadius * 2f, coneRadius * 2f),
                                    style = Stroke(width = 1.75f),
                                )
                                val yawRad = yawDeg * PI / 180.0
                                drawLine(
                                    color = primary.copy(alpha = 0.90f),
                                    start = center,
                                    end = Offset(
                                        center.x + cos(yawRad).toFloat() * coneRadius,
                                        center.y + sin(yawRad).toFloat() * coneRadius,
                                    ),
                                    strokeWidth = 1.75f,
                                )
                            }
                        }

                        if (isObjectMode) {
                            for (obj in nearbyObjects) {
                                val p = RadarAccessibility.regionCoordsToCanvasOffset(
                                    obj.worldPos.x,
                                    obj.worldPos.y,
                                    size.width,
                                    size.height,
                                )
                                val isSelectedObj = selectedObjectLocalId == obj.localId
                                val inChatRange = obj.distanceMeters <= RadarAccessibility.SAY_RANGE_METERS
                                val blipColor = if (inChatRange) okColor else primary
                                if (isSelectedObj) {
                                    drawCircle(
                                        color = secondary,
                                        radius = 13f,
                                        center = p,
                                        style = Stroke(width = 3f),
                                    )
                                }
                                drawCircle(selfHalo, 8f, p)
                                drawCircle(blipColor, 5.5f, p)
                            }
                        } else {
                            for (a in nearby) {
                                val p = RadarAccessibility.regionCoordsToCanvasOffset(
                                    a.x.toFloat(),
                                    a.y.toFloat(),
                                    size.width,
                                    size.height,
                                )
                                val isSelected = selectedAvatar?.id == a.id
                                if (isSelected) {
                                    drawCircle(
                                        color = secondary,
                                        radius = 14f,
                                        center = p,
                                        style = Stroke(width = 3f),
                                    )
                                }
                                when (RadarAccessibility.resolveMarkerKind(a.id, friendIdSet, mutedIds)) {
                                    RadarMarkerKind.FRIEND -> {
                                        val haloPath = Path().apply {
                                            moveTo(p.x, p.y - 10f)
                                            lineTo(p.x + 10f, p.y)
                                            lineTo(p.x, p.y + 10f)
                                            lineTo(p.x - 10f, p.y)
                                            close()
                                        }
                                        val diamondPath = Path().apply {
                                            moveTo(p.x, p.y - 7.5f)
                                            lineTo(p.x + 7.5f, p.y)
                                            lineTo(p.x, p.y + 7.5f)
                                            lineTo(p.x - 7.5f, p.y)
                                            close()
                                        }
                                        drawPath(haloPath, color = selfHalo)
                                        drawPath(diamondPath, color = okColor)
                                        drawPath(diamondPath, color = selfHalo, style = Stroke(width = 1.25f))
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
                                            color = outline,
                                            topLeft = Offset(p.x - half, p.y - half),
                                            size = Size(half * 2f, half * 2f),
                                            style = Stroke(width = 2f),
                                        )
                                        val cross = 4.5f
                                        drawLine(
                                            color = outline,
                                            start = Offset(p.x - cross, p.y - cross),
                                            end = Offset(p.x + cross, p.y + cross),
                                            strokeWidth = 2f,
                                        )
                                        drawLine(
                                            color = outline,
                                            start = Offset(p.x + cross, p.y - cross),
                                            end = Offset(p.x - cross, p.y + cross),
                                            strokeWidth = 2f,
                                        )
                                    }

                                    RadarMarkerKind.RESIDENT -> {
                                        drawCircle(selfHalo, 9f, p)
                                        drawCircle(primary, 7f, p)
                                    }
                                }
                            }
                        }

                        me?.let { selfPos ->
                            val center = RadarAccessibility.regionCoordsToCanvasOffset(
                                selfPos.x,
                                selfPos.y,
                                size.width,
                                size.height,
                            )
                            drawCircle(selfHalo, 11f, center)
                            drawCircle(selfFill, 8f, center, style = Stroke(width = 2.25f))
                            drawCircle(selfFill, 3.5f, center)
                        }
                    }
                }
            }
            RadarShapeLegend(
                friendColor = okColor,
                residentColor = primary,
                blockedColor = cs.onSurfaceVariant,
                selfColor = selfFill,
            )
        }
    }

    val nearbyList: @Composable (Modifier) -> Unit = { mod ->
        Column(mod) {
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
            // Single compact themed selection bar when an avatar is selected from radar canvas or list
            selectedAvatar?.let { target ->
                val isFriend = friends.any { it.id == target.id }
                val isBlocked = target.id in mutedIds
                val isFollowingThis = (autoPilot as? AutoPilotState.Following)?.targetId == target.id
                val distLabel = target.distance?.let { "%.0f m".format(it) } ?: "— m"
                val relBadge = when {
                    isBlocked -> " · Blocked"
                    isFriend -> " · Friend"
                    else -> ""
                }
                val coordsText = if (hideLocation) "(—, —, —)" else "(${target.x}, ${target.y}, ${target.z})"
                ThemedToolPanel(
                    title = if (hideNames) "A resident" else (target.name ?: "—"),
                    subtitle = "$coordsText · $distLabel$relBadge",
                    onClose = { selectedAvatarId = null },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("radar_selected_action_bar"),
                ) {
                    ThemedFlowActionRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalSpacing = 6.dp,
                        verticalSpacing = 6.dp,
                    ) {
                        val selectedDisplayName = if (hideNames) "A resident" else target.name
                        val teleportLabel = stringResource(R.string.social_info_teleport)
                        ThemedHudChip(
                            label = teleportLabel,
                            icon = Icons.Filled.Place,
                            active = true,
                            enabled = isConnected,
                            accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                teleportLabel,
                                selectedDisplayName,
                                "resident",
                            ),
                            onClick = {
                                val _ = runConnectedSessionAction(host.session) {
                                    host.session.teleportToAvatar(target.id)
                                }
                            },
                            modifier = Modifier.testTag("radar_action_teleport"),
                        )
                        val offerLabel = stringResource(R.string.social_people_offer)
                        ThemedHudChip(
                            label = offerLabel,
                            icon = Icons.AutoMirrored.Filled.Send,
                            enabled = isConnected,
                            accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                offerLabel,
                                selectedDisplayName,
                                "resident",
                            ),
                            onClick = {
                                val _ = runConnectedSessionAction(host.session) {
                                    host.session.offerTeleport(target.id)
                                }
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
                                selectedDisplayName,
                                "resident",
                            ),
                            onClick = {
                                val _ = runConnectedSessionAction(host.session) {
                                    host.session.requestTeleport(target.id)
                                }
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
                                selectedDisplayName,
                                "resident",
                            ),
                            onClick = {
                                if (isFollowingThis) {
                                    host.session.stopAutoPilot("Stopped following")
                                } else {
                                    val _ = runConnectedSessionAction(host.session) {
                                        host.session.startFollowAvatar(target.id, target.name)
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
                                selectedDisplayName,
                                "resident",
                            ),
                            onClick = {
                                val scenePos = host.session.scene.findByFullId(target.id)?.position
                                val lookPos = scenePos ?: Vec3(
                                    target.x.toFloat(),
                                    target.y.toFloat(),
                                    target.z.toFloat(),
                                )
                                host.focusCameraTarget.value = lookPos
                            },
                            modifier = Modifier.testTag("radar_action_lookat"),
                        )
                        val walkToLabel = stringResource(R.string.social_people_walk_to)
                        ThemedHudChip(
                            label = walkToLabel,
                            icon = Icons.AutoMirrored.Filled.DirectionsWalk,
                            accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                walkToLabel,
                                selectedDisplayName,
                                "resident",
                            ),
                            onClick = {
                                host.session.startAutoPilotTo(
                                    target.x.toFloat(),
                                    target.y.toFloat(),
                                    target.z.toFloat(),
                                    label = target.name ?: "Resident",
                                )
                            },
                            modifier = Modifier.testTag("radar_action_walk"),
                        )
                        ThemedHudChip(
                            label = "IM",
                            icon = Icons.AutoMirrored.Filled.Chat,
                            accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                "IM",
                                selectedDisplayName,
                                "resident",
                            ),
                            onClick = { host.imTarget.value = target.id to (target.name ?: "—") },
                            modifier = Modifier.testTag("radar_action_im"),
                        )
                        val friendActionLabel = if (isFriend) "Unfriend" else "Add Friend"
                        ThemedHudChip(
                            label = friendActionLabel,
                            icon = if (isFriend) Icons.Filled.PersonRemove else Icons.Filled.PersonAdd,
                            enabled = isConnected,
                            accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                friendActionLabel,
                                selectedDisplayName,
                                "resident",
                            ),
                            onClick = {
                                if (isFriend) {
                                    confirmRemoveFriendId = target.id to (target.name ?: "Resident")
                                } else {
                                    val _ = runConnectedSessionAction(host.session) {
                                        host.session.sendFriendRequest(target.id)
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
                                selectedDisplayName,
                                "resident",
                            ),
                            onClick = {
                                host.openPaymentModal(PaymentTarget.Resident(target.id, target.name ?: "—"))
                            },
                            modifier = Modifier.testTag("radar_action_pay"),
                        )
                        val profileRadarLabel = stringResource(R.string.social_people_profile)
                        ThemedHudChip(
                            label = profileRadarLabel,
                            icon = Icons.Filled.Info,
                            accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                profileRadarLabel,
                                selectedDisplayName,
                                "resident",
                            ),
                            onClick = { profileOf = target.id to (target.name ?: "—") },
                            modifier = Modifier.testTag("radar_action_profile"),
                        )
                        val blockRadarLabel = stringResource(
                            if (isBlocked) R.string.chat_action_unblock else R.string.chat_action_block,
                        )
                        ThemedHudChip(
                            label = blockRadarLabel,
                            icon = Icons.Filled.Block,
                            accent = if (isBlocked) cs.primary else cs.error,
                            checked = isBlocked,
                            enabled = isConnected,
                            accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                blockRadarLabel,
                                selectedDisplayName,
                                "resident",
                            ),
                            onClick = {
                                val label = target.name.orEmpty()
                                val _ = runConnectedSessionAction(host.session) {
                                    if (isBlocked) {
                                        host.session.unmuteEntity(target.id, label)
                                    } else {
                                        host.session.muteEntity(target.id, label, isObject = false)
                                    }
                                }
                            },
                            modifier = Modifier.testTag("radar_action_block"),
                        )
                        val reportRadarLabel = stringResource(R.string.report_abuse_title)
                        ThemedHudChip(
                            label = reportRadarLabel,
                            icon = Icons.Filled.Flag,
                            accent = cs.error,
                            accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                reportRadarLabel,
                                selectedDisplayName,
                                "resident",
                            ),
                            onClick = {
                                host.openAbuseReport(
                                    ViewerHost.AbuseReportTarget(
                                        abuserId = target.id,
                                        abuserName = target.name,
                                        position = Vec3(target.x.toFloat(), target.y.toFloat(), target.z.toFloat()),
                                    ),
                                )
                            },
                            modifier = Modifier.testTag("radar_action_report_abuse"),
                        )
                    }
                }
            }

            val inChatCount = if (isObjectMode) {
                nearbyObjects.count { it.distanceMeters <= RadarAccessibility.SAY_RANGE_METERS }
            } else {
                displayedNearby.count { (it.distance?.toFloat() ?: Float.MAX_VALUE) <= RadarAccessibility.SAY_RANGE_METERS }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (isObjectMode) {
                        pluralStringResource(R.plurals.radar_object_census, nearbyObjects.size, nearbyObjects.size, inChatCount)
                    } else {
                        pluralStringResource(R.plurals.radar_avatar_census, displayedNearby.size, displayedNearby.size, inChatCount)
                    },
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.testTag("radar_census_header"),
                )
                if (!isObjectMode) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThemedHudChip(
                            label = stringResource(
                                if (conferenceSelectMode) R.string.social_conference_cancel else R.string.social_conference_select,
                            ),
                            icon = Icons.Filled.Groups,
                            checked = conferenceSelectMode,
                            onClick = {
                                conferenceSelectMode = !conferenceSelectMode
                                selectedConferenceIds = emptySet()
                                if (conferenceSelectMode) selectedAvatarId = null
                            },
                            modifier = Modifier.testTag("radar_conference_select_toggle"),
                        )
                        ThemedChip(
                            selected = freezeOrder,
                            onClick = { freezeOrder = !freezeOrder },
                            label = { Text(stringResource(R.string.social_radar_freeze_order)) },
                            modifier = Modifier.testTag("radar_toggle_freeze_order"),
                        )
                    }
                }
            }
            if (isObjectMode) {
                if (nearbyObjects.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.radar_objects_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.testTag("radar_objects_empty"),
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .testTag("radar_object_list"),
                    ) {
                        items(nearbyObjects, key = { it.localId }) { obj ->
                            val isSelectedObj = selectedObjectLocalId == obj.localId
                            val inChatRange = obj.distanceMeters <= RadarAccessibility.SAY_RANGE_METERS
                            val zDelta = RadarElevationLogic.computeElevationDeltaMeters(obj.worldPos.z, refPos.z)
                            val bearing = RadarElevationLogic.computeCompassBearing(
                                obj.worldPos.x - refPos.x,
                                obj.worldPos.y - refPos.y,
                            )
                            val attrLabel = when {
                                obj.isScripted -> stringResource(R.string.radar_object_scripted)
                                obj.isLight -> stringResource(R.string.radar_object_light)
                                obj.isAttachment -> stringResource(R.string.radar_object_attachment)
                                else -> stringResource(R.string.radar_object_static)
                            }
                            val displayName = obj.name.takeIf { it.isNotBlank() }
                                ?: stringResource(R.string.radar_object_unnamed)
                            SafeListItem(
                                leadingContent = {
                                    Surface(
                                        shape = MaterialTheme.shapes.small,
                                        color = cs.surfaceContainerHigh,
                                        border = BorderStroke(1.dp, cs.outlineVariant),
                                        modifier = Modifier.size(36.dp),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = Icons.Filled.ViewInAr,
                                                contentDescription = null,
                                                tint = if (inChatRange) okColor else primary,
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
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            text = if (hideLocation) attrLabel else "$bearing · $attrLabel",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (isSelectedObj) {
                                            ThemedFlowActionRow(
                                                horizontalSpacing = 6.dp,
                                                verticalSpacing = 4.dp,
                                            ) {
                                                ThemedHudChip(
                                                    label = stringResource(R.string.radar_object_focus),
                                                    icon = Icons.Filled.CenterFocusStrong,
                                                    onClick = { host.focusCameraTarget.value = obj.worldPos },
                                                    modifier = Modifier.testTag("radar_object_focus_${obj.localId}"),
                                                )
                                                ThemedHudChip(
                                                    label = stringResource(R.string.radar_object_beacon),
                                                    icon = Icons.Filled.Place,
                                                    onClick = {
                                                        host.activeBeacon.value = WorldBeacon(
                                                            label = displayName,
                                                            position = obj.worldPos,
                                                            localId = obj.localId,
                                                        )
                                                    },
                                                    modifier = Modifier.testTag("radar_object_track_${obj.localId}"),
                                                )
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
                                            deltaMeters = zDelta,
                                            hideLocation = hideLocation,
                                        )
                                        RadarDistanceChip(
                                            distanceMeters = obj.distanceMeters,
                                            inChatRange = inChatRange,
                                        )
                                    }
                                },
                                containerColor = if (isSelectedObj) cs.secondaryContainer.copy(alpha = 0.45f) else Color.Transparent,
                                modifier = Modifier
                                    .testTag("radar_object_row_${obj.localId}")
                                    .semantics { selected = isSelectedObj }
                                    .clickable(role = Role.Button) {
                                        selectedObjectLocalId = if (selectedObjectLocalId == obj.localId) null else obj.localId
                                    },
                            )
                            HorizontalDivider(color = cs.outlineVariant)
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .onFocusChanged { focusState -> listHasFocus = focusState.hasFocus },
                ) {
                    items(displayedNearby, key = { it.id }) { a ->
                        val blocked = a.id in mutedIds
                        val isFriend = friends.any { it.id == a.id }
                        val isConferenceSelected = conferenceSelectMode && a.id in selectedConferenceIds
                        val isSelected = if (conferenceSelectMode) isConferenceSelected else selectedAvatar?.id == a.id
                        val coordsDetail = if (hideLocation) "x —  y —  z —" else "x ${a.x}  y ${a.y}  z ≈ ${a.z}"
                        val detail = "$coordsDetail  ·  " +
                            (a.distance?.let { "%.0f m".format(it) } ?: "— m") +
                            (if (isFriend) "  ·  Friend" else "") +
                            (if (blocked) "  ·  Blocked" else "")
                        val residentDisplayName = if (hideNames) "A resident" else a.name
                        val markerKind = RadarAccessibility.resolveMarkerKind(a.id, friendIdSet, mutedIds)
                        val avatarZDelta = RadarElevationLogic.computeElevationDeltaMeters(a.z.toFloat(), refPos.z)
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
                                    RadarMarkerIcon(
                                        kind = markerKind,
                                        color = when (markerKind) {
                                            RadarMarkerKind.FRIEND -> okColor
                                            RadarMarkerKind.BLOCKED -> cs.onSurfaceVariant
                                            RadarMarkerKind.RESIDENT -> primary
                                        },
                                        outlineColor = cs.onSurfaceVariant,
                                    )
                                }
                            },
                            headlineContent = {
                                Text(
                                    text = residentDisplayName ?: "—",
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            supportingContent = {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = detail,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (isFriend || blocked) {
                                        @OptIn(ExperimentalLayoutApi::class)
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            if (isFriend) {
                                                ThemedStatusBadge(
                                                    label = "Friend",
                                                    icon = Icons.Filled.Check,
                                                    tone = StatusBadgeTone.POSITIVE,
                                                    stateDescriptionText = "Friend",
                                                )
                                            }
                                            if (blocked) {
                                                ThemedStatusBadge(
                                                    label = "Blocked",
                                                    icon = Icons.Filled.Block,
                                                    tone = StatusBadgeTone.ERROR,
                                                    stateDescriptionText = "Blocked",
                                                )
                                            }
                                        }
                                    }
                                }
                            },
                            trailingContent = {
                                RadarElevationBadge(
                                    deltaMeters = avatarZDelta,
                                    hideLocation = hideLocation,
                                )
                            },
                            containerColor = when {
                                isConferenceSelected -> cs.primaryContainer.copy(alpha = 0.45f)
                                isSelected -> cs.secondaryContainer.copy(alpha = 0.45f)
                                else -> Color.Transparent
                            },
                            modifier = Modifier
                                .testTag("radar_row_${a.id}")
                                .semantics { selected = isSelected }
                                .clickable(role = Role.Button) {
                                    if (conferenceSelectMode) {
                                        if (a.id != host.session.selfId) {
                                            selectedConferenceIds = if (a.id in selectedConferenceIds) {
                                                selectedConferenceIds - a.id
                                            } else {
                                                selectedConferenceIds + a.id
                                            }
                                        }
                                    } else {
                                        selectedAvatarId = if (selectedAvatarId == a.id) null else a.id
                                    }
                                },
                        )
                        HorizontalDivider(color = cs.outlineVariant)
                    }
                }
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
                nearbyList(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            val plotSize = minOf(availW, availH * 0.42f)
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                radarPlot(Modifier.size(plotSize))
                nearbyList(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

internal object RadarElevationLogic {
    private val COMPASS_POINTS = arrayOf(
        "N", "NNE", "NE", "ENE",
        "E", "ESE", "SE", "SSE",
        "S", "SSW", "SW", "WSW",
        "W", "WNW", "NW", "NNW",
    )

    fun computeElevationDeltaMeters(targetZ: Float, selfZ: Float): Int = (targetZ - selfZ).roundToInt()

    fun formatElevationDelta(deltaMeters: Int): String = when {
        deltaMeters > 0 -> "+${deltaMeters}m"
        deltaMeters < 0 -> "${deltaMeters}m"
        else -> "LEVEL"
    }

    fun computeCompassBearing(dx: Float, dy: Float): String {
        if (dx == 0f && dy == 0f) return "N"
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
    val label = when {
        hideLocation || deltaMeters == null -> stringResource(R.string.radar_elevation_hidden)
        deltaMeters == 0 -> stringResource(R.string.radar_elevation_level)
        else -> RadarElevationLogic.formatElevationDelta(deltaMeters)
    }
    val containerColor = when {
        hideLocation || deltaMeters == null || deltaMeters == 0 -> cs.surfaceContainerHigh
        deltaMeters > 0 -> cs.tertiaryContainer.copy(alpha = 0.28f)
        else -> lp.warn.copy(alpha = 0.22f)
    }
    val preferredFg = when {
        hideLocation || deltaMeters == null || deltaMeters == 0 -> cs.onSurfaceVariant
        deltaMeters > 0 -> cs.tertiary
        else -> lp.warn
    }
    val contentColor = ColorContrast.ensureMinContrast(
        fg = preferredFg,
        bg = cs.surfaceContainerHigh,
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )
    Surface(
        modifier = modifier.testTag("radar_elevation_badge"),
        shape = MaterialTheme.shapes.small,
        color = containerColor,
        border = BorderStroke(1.dp, cs.outlineVariant),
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
    val bgColor = if (inChatRange) lp.ok.copy(alpha = 0.14f) else cs.surfaceContainerLow
    val borderColor = if (inChatRange) lp.ok.copy(alpha = 0.55f) else cs.outlineVariant
    val textColor = ColorContrast.ensureMinContrast(
        fg = if (inChatRange) lp.ok else cs.onSurface,
        bg = cs.surfaceContainerLow,
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )
    Surface(
        modifier = modifier.testTag("radar_distance_chip"),
        shape = MaterialTheme.shapes.small,
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Text(
            text = "${distanceMeters.roundToInt()}m",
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
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .testTag("radar_shape_legend")
            .semantics(mergeDescendants = true) {
                contentDescription = "Radar legend: Diamond is Friend, Circle is Resident, Crossed square is Blocked, Crosshair is You"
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
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Spacer(Modifier.weight(1f))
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
