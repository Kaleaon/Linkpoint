package app.linkpoint.viewer.ui

import android.content.Intent
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AddLocationAlt
import androidx.compose.material.icons.filled.AttachMoney
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.FlightTakeoff
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.linkpoint.core.model.AvatarClassifiedDetail
import app.linkpoint.core.model.AvatarClassifiedSummary
import app.linkpoint.core.model.AvatarGroupEntry
import app.linkpoint.core.model.AvatarPickDetail
import app.linkpoint.core.model.AvatarPickSummary
import app.linkpoint.core.model.AvatarProfile
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.AsyncLoadState
import app.linkpoint.viewer.ui.components.LinkpointAsyncStateContainer
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointFieldError
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

private enum class ProfileTab(@StringRes val labelRes: Int) {
    ABOUT(R.string.social_profile_tab_about),
    GROUPS(R.string.social_profile_tab_groups),
    PICKS(R.string.social_profile_tab_picks),
    CLASSIFIEDS(R.string.social_profile_tab_classifieds),
    NOTES(R.string.social_profile_tab_notes),
}

/**
 * Full resident profile dialog with desktop viewer (Firestorm / Official Viewer) parity:
 * - **About**: Live SL/FL portrait previews, Second Life & First Life biographies, born date,
 *   clickable partner profile jump, search visibility flag, safe web URL, and own-profile editing.
 * - **Picks**: Browse picks, inspect snapshots & locations, teleport directly to picks, and
 *   create, edit (preserving or updating location), or delete own picks.
 * - **Classifieds**: Browse classifieds, inspect snapshots/category/fee/flags, teleport, and
 *   create, edit, or delete own listings with configurable category, listing fee, and flags.
 * - **Notes**: Load and save private grid-stored notes per resident with live character count.
 * - **Social Actions**: IM, Pay L$, Offer Teleport, Add Friend, Block/Unblock, and Copy UUID.
 */
@Composable
fun ProfileExtrasDialog(
    host: ViewerHost,
    id: UUID,
    name: String,
    loadingLabel: String = stringResource(R.string.loading_profile),
    onSendIm: (() -> Unit)? = null,
    onPayResident: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val isOwnProfile = id == host.session.selfId
    var tab by remember(id) { mutableStateOf(ProfileTab.ABOUT) }

    val profileLoadFailedMsg = stringResource(R.string.profile_load_failed)
    val picksLoadFailedMsg = stringResource(R.string.profile_picks_load_failed)
    val classifiedsLoadFailedMsg = stringResource(R.string.profile_classifieds_load_failed)
    val notesLoadFailedMsg = stringResource(R.string.profile_notes_load_failed)

    var profile by remember(id) { mutableStateOf<AvatarProfile?>(null) }
    var profileState by remember(id) { mutableStateOf<AsyncLoadState<AvatarProfile>>(AsyncLoadState.Loading()) }
    var profileLoadAttempt by remember(id) { mutableIntStateOf(0) }

    var editingBio by remember(id) { mutableStateOf(false) }
    var editAbout by remember(id) { mutableStateOf("") }
    var editFlAbout by remember(id) { mutableStateOf("") }
    var editUrl by remember(id) { mutableStateOf("") }
    var editImageId by remember(id) { mutableStateOf("") }
    var editFlImageId by remember(id) { mutableStateOf("") }
    var editAllowPublish by remember(id) { mutableStateOf(true) }
    var editMaturePublish by remember(id) { mutableStateOf(false) }
    var showAdvancedUuidFields by remember(id) { mutableStateOf(false) }
    var activeTexturePickerSlot by remember(id) { mutableStateOf<ProfilePortraitSlot?>(null) }
    var showEditDisplayName by remember(id) { mutableStateOf(false) }
    var inspectedGroup by remember(id) { mutableStateOf<AvatarGroupEntry?>(null) }

    var picks by remember(id) { mutableStateOf<List<AvatarPickSummary>>(emptyList()) }
    var picksState by remember(id) { mutableStateOf<AsyncLoadState<List<AvatarPickSummary>>>(AsyncLoadState.Idle) }
    var picksLoadAttempt by remember(id) { mutableIntStateOf(0) }
    var selectedPick by remember(id) { mutableStateOf<AvatarPickDetail?>(null) }
    var pickDetailLoading by remember(id) { mutableStateOf(false) }
    var showPickForm by remember(id) { mutableStateOf(false) }
    var editingPickId by remember(id) { mutableStateOf<UUID?>(null) }
    var pickTitleInput by remember(id) { mutableStateOf("") }
    var pickDescInput by remember(id) { mutableStateOf("") }
    var pickUseCurrentLoc by remember(id) { mutableStateOf(true) }

    var classifieds by remember(id) { mutableStateOf<List<AvatarClassifiedSummary>>(emptyList()) }
    var classifiedsState by remember(id) {
        mutableStateOf<AsyncLoadState<List<AvatarClassifiedSummary>>>(AsyncLoadState.Idle)
    }
    var classifiedsLoadAttempt by remember(id) { mutableIntStateOf(0) }
    var selectedClassified by remember(id) { mutableStateOf<AvatarClassifiedDetail?>(null) }
    var classifiedDetailLoading by remember(id) { mutableStateOf(false) }
    var showAdForm by remember(id) { mutableStateOf(false) }
    var editingAdId by remember(id) { mutableStateOf<UUID?>(null) }
    var adTitleInput by remember(id) { mutableStateOf("") }
    var adDescInput by remember(id) { mutableStateOf("") }
    var adFeeInput by remember(id) { mutableStateOf("50") }
    var slImageUuidError by remember(id) { mutableStateOf<String?>(null) }
    var flImageUuidError by remember(id) { mutableStateOf<String?>(null) }
    var adFeeError by remember(id) { mutableStateOf<String?>(null) }
    var adCategory by remember(id) { mutableStateOf(ClassifiedCategory.SHOPPING) }
    var adAutoRenew by remember(id) { mutableStateOf(false) }
    var adMature by remember(id) { mutableStateOf(false) }
    var adUseCurrentLoc by remember(id) { mutableStateOf(true) }

    var notes by remember(id) { mutableStateOf("") }
    var savedNotes by remember(id) { mutableStateOf("") }
    var notesState by remember(id) { mutableStateOf<AsyncLoadState<String>>(AsyncLoadState.Idle) }
    var notesLoadAttempt by remember(id) { mutableIntStateOf(0) }

    var statusText by remember(id) { mutableStateOf<String?>(null) }
    var statusIsError by remember(id) { mutableStateOf(false) }

    val knownNames by host.session.knownNames.collectAsState()
    val avatarNames by host.session.avatarNames.collectAsState()
    val avatarGroupsMap by host.session.avatarGroups.collectAsState()
    val friends by host.session.friends.collectAsState()
    val mutedIds by host.session.mutedIds.collectAsState()
    val currentRegion by host.session.region.collectAsState()
    val isFriend = remember(friends, id) { friends.any { it.id == id } }
    val isBlocked = remember(mutedIds, id) { id in mutedIds }
    val avatarNameEntry = avatarNames[id]
    val publicGroups = avatarGroupsMap[id].orEmpty()

    fun setStatus(message: String, isError: Boolean = false) {
        statusIsError = isError
        statusText = message
    }

    LaunchedEffect(id, profileLoadAttempt) {
        profileState = AsyncLoadState.Loading(loadingLabel)
        try {
            val loaded = host.session.requestProfile(id)
            profile = loaded
            if (loaded != null) {
                editAbout = loaded.about
                editFlAbout = loaded.flAbout
                editUrl = loaded.profileUrl
                editImageId = loaded.imageId?.toString().orEmpty()
                editFlImageId = loaded.flImageId?.toString().orEmpty()
                editAllowPublish = (loaded.flags and ProfileFlagBits.ALLOW_PUBLISH) != 0L
                editMaturePublish = (loaded.flags and ProfileFlagBits.MATURE_PUBLISH) != 0L
                loaded.partnerId?.let { pid -> host.session.requestAgentName(pid) }
                profileState = AsyncLoadState.Loaded(loaded)
            } else {
                profileState = AsyncLoadState.Error(profileLoadFailedMsg)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            profile = null
            profileState = AsyncLoadState.Error(profileLoadFailedMsg)
        }
    }

    LaunchedEffect(id, tab, picksLoadAttempt) {
        if (tab == ProfileTab.PICKS && (picksState is AsyncLoadState.Idle || picksState is AsyncLoadState.Error)) {
            picksState = AsyncLoadState.Loading()
            try {
                val loaded = host.session.requestAvatarPicks(id)
                picks = loaded
                picksState = if (loaded.isEmpty()) AsyncLoadState.Empty() else AsyncLoadState.Loaded(loaded)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                picksState = AsyncLoadState.Error(picksLoadFailedMsg)
            }
        }
    }

    LaunchedEffect(id, tab, classifiedsLoadAttempt) {
        if (
            tab == ProfileTab.CLASSIFIEDS &&
            (classifiedsState is AsyncLoadState.Idle || classifiedsState is AsyncLoadState.Error)
        ) {
            classifiedsState = AsyncLoadState.Loading()
            try {
                val loaded = host.session.requestAvatarClassifieds(id)
                classifieds = loaded
                classifiedsState = if (loaded.isEmpty()) AsyncLoadState.Empty() else AsyncLoadState.Loaded(loaded)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                classifiedsState = AsyncLoadState.Error(classifiedsLoadFailedMsg)
            }
        }
    }

    LaunchedEffect(id, tab, notesLoadAttempt) {
        if (tab == ProfileTab.NOTES && (notesState is AsyncLoadState.Idle || notesState is AsyncLoadState.Error)) {
            notesState = AsyncLoadState.Loading()
            try {
                val loadedNotes = host.session.requestAvatarNotes(id)
                if (loadedNotes != null) {
                    notes = loadedNotes
                    savedNotes = loadedNotes
                    notesState = AsyncLoadState.Loaded(loadedNotes)
                } else {
                    notesState = AsyncLoadState.Error(notesLoadFailedMsg)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notesState = AsyncLoadState.Error(notesLoadFailedMsg)
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { host.worldInput.textInputFocused = false }
    }

    val residentFallback = stringResource(R.string.social_profile_resident_profile)
    val yourProfileLabel = stringResource(R.string.social_profile_your_resident_profile)
    val resolvedTitle = avatarNameEntry?.displayName?.takeIf { it.isNotBlank() }
        ?: name.ifBlank { knownNames[id] ?: residentFallback }
    val resolvedSubtitle = buildString {
        val usernamePart = avatarNameEntry?.canonicalUsername?.takeIf { it.isNotBlank() }
            ?: avatarNameEntry?.legacyFullName?.takeIf { it.isNotBlank() && !it.equals(resolvedTitle, ignoreCase = true) }
        if (usernamePart != null) {
            append(usernamePart)
            append(" · ")
        }
        append(if (isOwnProfile) yourProfileLabel else residentFallback)
        val onlineFlag = profile?.let { (it.flags and ProfileFlagBits.ONLINE) != 0L } == true
        if (!isOwnProfile && onlineFlag) append(" · Online")
        if (!isOwnProfile && isBlocked) append(" · Blocked")
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            ThemedToolPanel(
                title = resolvedTitle,
                subtitle = resolvedSubtitle,
                accentColor = cs.primary,
                onClose = onDismiss,
                headerActions = if (isOwnProfile && host.session.canSetDisplayName) {
                    {
                        ThemedButton(
                            onClick = { showEditDisplayName = true },
                            variant = ThemedButtonVariant.TONAL,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("profile_edit_display_name_btn"),
                        ) {
                            Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.social_profile_edit_display_name),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                } else {
                    null
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 540.dp)
                    .heightIn(max = 660.dp)
                    .testTag("profile_dialog"),
            ) {
                // Tab bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ThemedHudChip(
                        label = stringResource(ProfileTab.ABOUT.labelRes),
                        icon = Icons.Filled.Person,
                        selected = tab == ProfileTab.ABOUT,
                        role = Role.Tab,
                        onClick = {
                            tab = ProfileTab.ABOUT
                            statusText = null
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("profile_tab_about"),
                    )
                    ThemedHudChip(
                        label = stringResource(ProfileTab.GROUPS.labelRes),
                        icon = Icons.Filled.Groups,
                        selected = tab == ProfileTab.GROUPS,
                        role = Role.Tab,
                        onClick = {
                            tab = ProfileTab.GROUPS
                            statusText = null
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("profile_tab_groups"),
                    )
                    ThemedHudChip(
                        label = stringResource(ProfileTab.PICKS.labelRes),
                        icon = Icons.Filled.Star,
                        selected = tab == ProfileTab.PICKS,
                        role = Role.Tab,
                        onClick = {
                            tab = ProfileTab.PICKS
                            statusText = null
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("profile_tab_picks"),
                    )
                    ThemedHudChip(
                        label = stringResource(ProfileTab.CLASSIFIEDS.labelRes),
                        icon = Icons.Filled.Campaign,
                        selected = tab == ProfileTab.CLASSIFIEDS,
                        role = Role.Tab,
                        onClick = {
                            tab = ProfileTab.CLASSIFIEDS
                            statusText = null
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("profile_tab_classifieds"),
                    )
                    ThemedHudChip(
                        label = stringResource(ProfileTab.NOTES.labelRes),
                        icon = Icons.Filled.EditNote,
                        selected = tab == ProfileTab.NOTES,
                        role = Role.Tab,
                        onClick = {
                            tab = ProfileTab.NOTES
                            statusText = null
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("profile_tab_notes"),
                    )
                }

                statusText?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (statusIsError) cs.error else cs.primary,
                        modifier = Modifier.linkpointPoliteStatus(),
                    )
                }

                // Scrollable body
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (tab) {
                        ProfileTab.ABOUT -> {
                            LinkpointAsyncStateContainer(
                                state = profileState,
                                modifier = Modifier.fillMaxWidth(),
                                loadingLabel = loadingLabel,
                                loadingLayout = LinkpointLoadingLayout.Block,
                                errorMessage = profileLoadFailedMsg,
                                onRetry = { profileLoadAttempt++ },
                                testTagPrefix = "profile_about",
                            ) { loadedProfile ->
                                val p: AvatarProfile? = loadedProfile
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    // Portrait & metadata header
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalAlignment = Alignment.Top,
                                    ) {
                                        ProfileTexturePreview(
                                            host = host,
                                            textureId = p?.imageId,
                                            contentDescription = "$resolvedTitle profile picture",
                                            isAvatarPortrait = true,
                                            modifier = Modifier
                                                .size(88.dp)
                                                .testTag("profile_sl_portrait"),
                                        )
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Text(
                                                text = stringResource(R.string.social_profile_extras_born, p?.bornOn?.takeIf { it.isNotBlank() } ?: "—"),
                                                style = MaterialTheme.typography.labelMedium,
                                                color = cs.onSurfaceVariant,
                                            )
                                            p?.partnerId?.let { pid ->
                                                val pName = knownNames[pid] ?: host.session.knownName(pid) ?: pid.toString()
                                                ThemedButton(
                                                    onClick = { host.openProfile(pid, pName) },
                                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                                    modifier = Modifier
                                                        .defaultMinSize(minHeight = 48.dp)
                                                        .testTag("profile_partner_btn"),
                                                    variant = ThemedButtonVariant.TEXT,
                                                ) {
                                                    Text(
                                                        stringResource(R.string.social_profile_extras_partner, pName),
                                                        style = MaterialTheme.typography.labelMedium,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                            if (p != null) {
                                                val published = (p.flags and ProfileFlagBits.ALLOW_PUBLISH) != 0L
                                                Text(
                                                    text = if (published) "Listed in grid search" else "Hidden from search",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = cs.onSurfaceVariant,
                                                )
                                            }
                                            ThemedButton(
                                                onClick = {
                                                    if (copyTextToClipboard(context, "Resident UUID", id.toString())) {
                                                        setStatus("Copied resident UUID to clipboard.")
                                                    } else {
                                                        setStatus("Could not access clipboard.", isError = true)
                                                    }
                                                },
                                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                                modifier = Modifier
                                                    .defaultMinSize(minHeight = 48.dp)
                                                    .testTag("profile_copy_uuid_btn"),
                                                variant = ThemedButtonVariant.TEXT,
                                            ) {
                                                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text(stringResource(R.string.social_profile_extras_copy_uuid), style = MaterialTheme.typography.labelSmall)
                                            }
                                        }
                                    }

                                    if (!editingBio) {
                                        ThemedSectionTitle("Second Life")
                                        Text(
                                            text = p?.about?.ifBlank { "No profile biography." } ?: "No profile biography.",
                                            style = MaterialTheme.typography.bodyMedium,
                                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                        )
                                        if (!p?.flAbout.isNullOrBlank() || p?.flImageId != null) {
                                            ThemedSectionTitle("First Life")
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                verticalAlignment = Alignment.Top,
                                            ) {
                                                if (p.flImageId != null) {
                                                    ProfileTexturePreview(
                                                        host = host,
                                                        textureId = p.flImageId,
                                                        contentDescription = "First Life photo",
                                                        isAvatarPortrait = true,
                                                        modifier = Modifier
                                                            .size(64.dp)
                                                            .testTag("profile_fl_portrait"),
                                                    )
                                                }
                                                Text(
                                                    text = p.flAbout.ifBlank { "—" },
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                        }
                                        p?.profileUrl?.takeIf { it.isNotBlank() }?.let { rawUrl ->
                                            val safeWebUri = parseSafeHttpUri(rawUrl)
                                            if (safeWebUri != null) {
                                                ThemedButton(
                                                    onClick = {
                                                        val _ = runCatching {
                                                            context.startActivity(
                                                                Intent(Intent.ACTION_VIEW, safeWebUri)
                                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                                            )
                                                        }
                                                    },
                                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                                    variant = ThemedButtonVariant.TEXT,
                                                ) {
                                                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text(rawUrl, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                }
                                            } else {
                                                Text(stringResource(R.string.social_profile_extras_web, rawUrl), style = MaterialTheme.typography.labelSmall, color = cs.primary)
                                            }
                                        }
                                        if (isOwnProfile) {
                                            Surface(
                                                shape = MaterialTheme.shapes.medium,
                                                color = cs.surfaceContainerLow,
                                                border = BorderStroke(1.dp, cs.outlineVariant),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .testTag("profile_portraits_card"),
                                            ) {
                                                Column(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(12.dp),
                                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                                ) {
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                        verticalAlignment = Alignment.CenterVertically,
                                                    ) {
                                                        Text(
                                                            text = stringResource(R.string.social_profile_portraits_title),
                                                            style = MaterialTheme.typography.titleSmall,
                                                            fontWeight = FontWeight.SemiBold,
                                                        )
                                                        ThemedButton(
                                                            onClick = {
                                                                editAbout = p?.about ?: editAbout
                                                                editFlAbout = p?.flAbout ?: editFlAbout
                                                                editUrl = p?.profileUrl ?: editUrl
                                                                editImageId = p?.imageId?.toString().orEmpty()
                                                                editFlImageId = p?.flImageId?.toString().orEmpty()
                                                                if (p != null) {
                                                                    editAllowPublish = (p.flags and ProfileFlagBits.ALLOW_PUBLISH) != 0L
                                                                    editMaturePublish = (p.flags and ProfileFlagBits.MATURE_PUBLISH) != 0L
                                                                }
                                                                editingBio = true
                                                                activeTexturePickerSlot = ProfilePortraitSlot.SECOND_LIFE
                                                            },
                                                            variant = ThemedButtonVariant.TONAL,
                                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                                            modifier = Modifier
                                                                .defaultMinSize(minHeight = 48.dp)
                                                                .testTag("profile_portraits_quick_pick_btn"),
                                                        ) {
                                                            Icon(Icons.Filled.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                                                            Spacer(Modifier.width(6.dp))
                                                            Text(stringResource(R.string.social_profile_portrait_pick_from_inventory))
                                                        }
                                                    }
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                                    ) {
                                                        Column(
                                                            horizontalAlignment = Alignment.CenterHorizontally,
                                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                                        ) {
                                                            ProfileTexturePreview(
                                                                host = host,
                                                                textureId = p?.imageId,
                                                                contentDescription = stringResource(R.string.social_profile_portrait_second_life),
                                                                isAvatarPortrait = true,
                                                                modifier = Modifier.size(64.dp),
                                                            )
                                                            Text(
                                                                text = stringResource(R.string.social_profile_portrait_second_life),
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = cs.onSurfaceVariant,
                                                            )
                                                        }
                                                        Column(
                                                            horizontalAlignment = Alignment.CenterHorizontally,
                                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                                        ) {
                                                            ProfileTexturePreview(
                                                                host = host,
                                                                textureId = p?.flImageId,
                                                                contentDescription = stringResource(R.string.social_profile_portrait_first_life),
                                                                isAvatarPortrait = true,
                                                                modifier = Modifier.size(64.dp),
                                                            )
                                                            Text(
                                                                text = stringResource(R.string.social_profile_portrait_first_life),
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = cs.onSurfaceVariant,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                            ThemedButton(
                                                onClick = {
                                                    editAbout = p?.about ?: editAbout
                                                    editFlAbout = p?.flAbout ?: editFlAbout
                                                    editUrl = p?.profileUrl ?: editUrl
                                                    editImageId = p?.imageId?.toString().orEmpty()
                                                    editFlImageId = p?.flImageId?.toString().orEmpty()
                                                    if (p != null) {
                                                        editAllowPublish = (p.flags and ProfileFlagBits.ALLOW_PUBLISH) != 0L
                                                        editMaturePublish = (p.flags and ProfileFlagBits.MATURE_PUBLISH) != 0L
                                                    }
                                                    statusText = null
                                                    editingBio = true
                                                },
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .defaultMinSize(minHeight = 48.dp)
                                                    .testTag("profile_edit_own_btn"),
                                                variant = ThemedButtonVariant.OUTLINED,
                                            ) {
                                                Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text(stringResource(R.string.social_profile_extras_edit_own_profile))
                                            }
                                        }
                                    } else {
                                        ThemedTextField(
                                            value = editAbout,
                                            onValueChange = { editAbout = it.take(511) },
                                            label = { Text(stringResource(R.string.social_profile_extras_about_bio_second_life_511, editAbout.length)) },
                                            minLines = 3,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .worldTextInputFocus(host.worldInput)
                                                .testTag("profile_bio_input"),
                                        )
                                        ThemedTextField(
                                            value = editFlAbout,
                                            onValueChange = { editFlAbout = it.take(254) },
                                            label = { Text(stringResource(R.string.social_profile_extras_first_life_bio_254, editFlAbout.length)) },
                                            minLines = 2,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .worldTextInputFocus(host.worldInput)
                                                .testTag("profile_fl_bio_input"),
                                        )
                                        ThemedTextField(
                                            value = editUrl,
                                            onValueChange = { editUrl = it.take(254) },
                                            label = { Text(stringResource(R.string.social_profile_extras_web_url)) },
                                            singleLine = true,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .worldTextInputFocus(host.worldInput)
                                                .testTag("profile_url_input"),
                                        )
                                        ThemedSectionTitle(stringResource(R.string.social_profile_portraits_title))
                                        val editSlPreviewId = remember(editImageId) { parseOptionalUuid(editImageId).getOrNull() }
                                        val editFlPreviewId = remember(editFlImageId) { parseOptionalUuid(editFlImageId).getOrNull() }
                                        ProfilePortraitEditCard(
                                            host = host,
                                            title = stringResource(R.string.social_profile_portrait_second_life),
                                            textureId = editSlPreviewId,
                                            pickTag = "profile_pick_sl_portrait_btn",
                                            clearTag = "profile_clear_sl_portrait_btn",
                                            onPick = { activeTexturePickerSlot = ProfilePortraitSlot.SECOND_LIFE },
                                            onClear = {
                                                editImageId = ""
                                                slImageUuidError = null
                                            },
                                        )
                                        ProfilePortraitEditCard(
                                            host = host,
                                            title = stringResource(R.string.social_profile_portrait_first_life),
                                            textureId = editFlPreviewId,
                                            pickTag = "profile_pick_fl_portrait_btn",
                                            clearTag = "profile_clear_fl_portrait_btn",
                                            onPick = { activeTexturePickerSlot = ProfilePortraitSlot.FIRST_LIFE },
                                            onClear = {
                                                editFlImageId = ""
                                                flImageUuidError = null
                                            },
                                        )
                                        ThemedButton(
                                            onClick = { showAdvancedUuidFields = !showAdvancedUuidFields },
                                            variant = ThemedButtonVariant.TEXT,
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag("profile_advanced_uuid_toggle"),
                                        ) {
                                            Text(
                                                stringResource(
                                                    if (showAdvancedUuidFields) {
                                                        R.string.social_profile_portrait_advanced_uuid_hide
                                                    } else {
                                                        R.string.social_profile_portrait_advanced_uuid_show
                                                    },
                                                ),
                                            )
                                        }
                                        if (showAdvancedUuidFields) {
                                            ThemedTextField(
                                                value = editImageId,
                                                onValueChange = {
                                                    editImageId = it.trim()
                                                    slImageUuidError = null
                                                },
                                                label = { Text(stringResource(R.string.social_profile_extras_second_life_portrait_uuid_optional)) },
                                                isError = slImageUuidError != null,
                                                supportingText = slImageUuidError?.let { err -> { Text(err) } },
                                                singleLine = true,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .worldTextInputFocus(host.worldInput)
                                                    .linkpointFieldError(slImageUuidError)
                                                    .testTag("profile_image_uuid_input"),
                                            )
                                            ThemedTextField(
                                                value = editFlImageId,
                                                onValueChange = {
                                                    editFlImageId = it.trim()
                                                    flImageUuidError = null
                                                },
                                                label = { Text(stringResource(R.string.social_profile_extras_first_life_photo_uuid_optional)) },
                                                isError = flImageUuidError != null,
                                                supportingText = flImageUuidError?.let { err -> { Text(err) } },
                                                singleLine = true,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .worldTextInputFocus(host.worldInput)
                                                    .linkpointFieldError(flImageUuidError)
                                                    .testTag("profile_fl_image_uuid_input"),
                                            )
                                        }
                                        ThemedSwitchRow(
                                            title = "Show profile in grid search",
                                            checked = editAllowPublish,
                                            onCheckedChange = { editAllowPublish = it },
                                            modifier = Modifier.testTag("profile_allow_publish_switch"),
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            ThemedButton(
                                                onClick = {
                                                    val parsedSlImg = parseOptionalUuid(editImageId).getOrElse {
                                                        showAdvancedUuidFields = true
                                                        slImageUuidError = "Second Life Portrait UUID is not a valid UUID."
                                                        return@ThemedButton
                                                    }
                                                    val parsedFlImg = parseOptionalUuid(editFlImageId).getOrElse {
                                                        showAdvancedUuidFields = true
                                                        flImageUuidError = "First Life Photo UUID is not a valid UUID."
                                                        return@ThemedButton
                                                    }
                                                    slImageUuidError = null
                                                    flImageUuidError = null
                                                    val result = runCatching {
                                                        host.session.updateOwnProfile(
                                                            about = editAbout,
                                                            profileUrl = editUrl,
                                                            imageId = parsedSlImg,
                                                            flAbout = editFlAbout,
                                                            flImageId = parsedFlImg,
                                                            allowPublish = editAllowPublish,
                                                            maturePublish = editMaturePublish,
                                                        )
                                                    }
                                                    if (result.isSuccess) {
                                                        val updatedFlags = ((p?.flags ?: 0L) and (ProfileFlagBits.ALLOW_PUBLISH or ProfileFlagBits.MATURE_PUBLISH).inv()) or
                                                            (if (editAllowPublish) ProfileFlagBits.ALLOW_PUBLISH else 0L) or
                                                            (if (editMaturePublish) ProfileFlagBits.MATURE_PUBLISH else 0L)
                                                        val updatedProfile = (p ?: AvatarProfile(id, "", "", null, "", 0L)).copy(
                                                            about = editAbout,
                                                            flAbout = editFlAbout,
                                                            profileUrl = editUrl,
                                                            imageId = parsedSlImg,
                                                            flImageId = parsedFlImg,
                                                            flags = updatedFlags,
                                                        )
                                                        profile = updatedProfile
                                                        profileState = AsyncLoadState.Loaded(updatedProfile)
                                                        editingBio = false
                                                        setStatus("Profile saved to grid.")
                                                    } else {
                                                        setStatus(result.exceptionOrNull()?.message ?: "Could not save profile.", isError = true)
                                                    }
                                                },
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .defaultMinSize(minHeight = 48.dp)
                                                    .testTag("profile_save_own_btn"),
                                            ) { Text(stringResource(R.string.social_profile_extras_save_profile)) }
                                            ThemedButton(
                                                onClick = {
                                                    editingBio = false
                                                    statusText = null
                                                },
                                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                                variant = ThemedButtonVariant.TEXT,
                                            ) { Text(stringResource(R.string.social_info_cancel)) }
                                        }
                                    }
                                }
                            }
                        }

                        ProfileTab.GROUPS -> {
                            ThemedSectionTitle(stringResource(R.string.social_profile_groups_header, publicGroups.size))
                            when {
                                profileState is AsyncLoadState.Loading && publicGroups.isEmpty() -> LinkpointLoadingState(
                                    modifier = Modifier.fillMaxWidth(),
                                    layout = LinkpointLoadingLayout.Block,
                                    label = loadingLabel,
                                )

                                publicGroups.isEmpty() -> Text(
                                    text = stringResource(R.string.social_profile_groups_empty),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    modifier = Modifier.testTag("profile_groups_empty"),
                                )

                                else -> {
                                    for (group in publicGroups) {
                                        Surface(
                                            shape = MaterialTheme.shapes.small,
                                            color = cs.surfaceContainerLow,
                                            border = BorderStroke(1.dp, cs.outlineVariant),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = 56.dp)
                                                .clickable(role = Role.Button) {
                                                    inspectedGroup = group
                                                }
                                                .testTag("profile_group_item_${group.groupId}"),
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                ProfileTexturePreview(
                                                    host = host,
                                                    textureId = group.insigniaId,
                                                    contentDescription = group.groupName,
                                                    isAvatarPortrait = false,
                                                    modifier = Modifier.size(44.dp),
                                                )
                                                Column(
                                                    modifier = Modifier.weight(1f),
                                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                                ) {
                                                    Text(
                                                        text = group.groupName,
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        fontWeight = FontWeight.Medium,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    Text(
                                                        text = stringResource(R.string.social_profile_groups_tap_to_inspect),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = cs.onSurfaceVariant,
                                                    )
                                                }
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                                    contentDescription = null,
                                                    tint = cs.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        ProfileTab.PICKS -> {
                            if (isOwnProfile) {
                                ThemedButton(
                                    onClick = {
                                        if (showPickForm) {
                                            showPickForm = false
                                            editingPickId = null
                                        } else {
                                            editingPickId = null
                                            pickTitleInput = currentRegion?.name.orEmpty()
                                            pickDescInput = ""
                                            pickUseCurrentLoc = true
                                            showPickForm = true
                                        }
                                        statusText = null
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("profile_add_pick_toggle"),
                                    variant = ThemedButtonVariant.OUTLINED,
                                ) {
                                    Icon(Icons.Filled.AddLocationAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (showPickForm) "Hide Pick Form" else "Add Pick at Current Location")
                                }
                                if (showPickForm) {
                                    val isEditingPick = editingPickId != null
                                    ThemedSectionTitle(if (isEditingPick) "Edit Pick" else "New Pick")
                                    ThemedTextField(
                                        value = pickTitleInput,
                                        onValueChange = { pickTitleInput = it.take(63) },
                                        label = { Text(stringResource(R.string.social_profile_extras_pick_title)) },
                                        singleLine = true,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .worldTextInputFocus(host.worldInput)
                                            .testTag("profile_pick_title_input"),
                                    )
                                    ThemedTextField(
                                        value = pickDescInput,
                                        onValueChange = { pickDescInput = it.take(512) },
                                        label = { Text(stringResource(R.string.social_profile_extras_description)) },
                                        minLines = 2,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .worldTextInputFocus(host.worldInput)
                                            .testTag("profile_pick_desc_input"),
                                    )
                                    if (isEditingPick) {
                                        ThemedSwitchRow(
                                            title = "Set to current in-world location",
                                            summary = currentRegion?.name?.let { "Current region: $it" },
                                            checked = pickUseCurrentLoc,
                                            onCheckedChange = { pickUseCurrentLoc = it },
                                            modifier = Modifier.testTag("profile_pick_relocate_switch"),
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        ThemedButton(
                                            onClick = {
                                                val targetPickId = editingPickId ?: UUID.randomUUID()
                                                val existing = selectedPick?.takeIf { it.pickId == targetPickId }
                                                val preservedPos = if (isEditingPick && !pickUseCurrentLoc && existing != null) {
                                                    Triple(existing.posGlobalX, existing.posGlobalY, existing.posGlobalZ)
                                                } else {
                                                    null
                                                }
                                                val result = runCatching {
                                                    host.session.savePick(
                                                        name = pickTitleInput,
                                                        description = pickDescInput,
                                                        pickId = targetPickId,
                                                        posGlobal = preservedPos,
                                                        parcelId = if (preservedPos != null) existing?.parcelId else null,
                                                        snapshotId = existing?.snapshotId?.takeUnless { it == Messages.NULL_UUID },
                                                    )
                                                }
                                                if (result.isSuccess) {
                                                    val savedId = result.getOrThrow()
                                                    val title = pickTitleInput.trim().ifBlank { "My Pick" }
                                                    picks = if (picks.any { it.pickId == savedId }) {
                                                        picks.map { if (it.pickId == savedId) AvatarPickSummary(savedId, title) else it }
                                                    } else {
                                                        picks + AvatarPickSummary(savedId, title)
                                                    }
                                                    picksState = if (picks.isEmpty()) AsyncLoadState.Empty() else AsyncLoadState.Loaded(picks)
                                                    if (existing != null) {
                                                        selectedPick = existing.copy(
                                                            name = title,
                                                            description = pickDescInput.trim(),
                                                        )
                                                    }
                                                    editingPickId = null
                                                    pickTitleInput = ""
                                                    pickDescInput = ""
                                                    showPickForm = false
                                                    setStatus(if (isEditingPick) "Updated pick." else "Saved pick at current location.")
                                                } else {
                                                    setStatus(result.exceptionOrNull()?.message ?: "Could not save pick.", isError = true)
                                                }
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag("profile_save_pick_btn"),
                                        ) { Text(if (isEditingPick) "Update Pick" else "Save Pick") }
                                        ThemedButton(
                                            onClick = {
                                                showPickForm = false
                                                editingPickId = null
                                            },
                                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                            variant = ThemedButtonVariant.TEXT,
                                        ) { Text(stringResource(R.string.social_info_cancel)) }
                                    }
                                }
                            }

                            LinkpointAsyncStateContainer(
                                state = picksState,
                                modifier = Modifier.fillMaxWidth(),
                                loadingLabel = "Loading picks…",
                                loadingLayout = LinkpointLoadingLayout.Block,
                                emptyMessage = stringResource(R.string.social_profile_extras_no_picks_listed),
                                errorMessage = picksLoadFailedMsg,
                                onRetry = { picksLoadAttempt++ },
                                testTagPrefix = "profile_picks",
                            ) { loadedPicks ->
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    for (pk in loadedPicks) {
                                        Surface(
                                            shape = MaterialTheme.shapes.small,
                                            color = if (selectedPick?.pickId == pk.pickId) {
                                                cs.primaryContainer.copy(alpha = 0.45f)
                                            } else {
                                                cs.surfaceContainerLow
                                            },
                                            border = BorderStroke(1.dp, cs.outlineVariant),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = 48.dp)
                                                .clickable(role = Role.Button) {
                                                    scope.launch {
                                                        pickDetailLoading = true
                                                        statusText = null
                                                        val detail = runCatching { host.session.requestPickDetail(id, pk.pickId) }.getOrNull()
                                                        selectedPick = detail
                                                        if (detail == null) {
                                                            setStatus("Could not load details for \"${pk.name.ifBlank { "Pick" }}\".", isError = true)
                                                        }
                                                        pickDetailLoading = false
                                                    }
                                                }
                                                .testTag("profile_pick_item_${pk.pickId}"),
                                        ) {
                                            Row(
                                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    pk.name.ifBlank { "Untitled Pick" },
                                                    Modifier.weight(1f),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                )
                                                if (isOwnProfile) {
                                                    IconButton(
                                                        onClick = {
                                                            val del = runCatching { host.session.deletePick(pk.pickId) }
                                                            if (del.isSuccess) {
                                                                picks = picks.filterNot { it.pickId == pk.pickId }
                                                                picksState = if (picks.isEmpty()) AsyncLoadState.Empty() else AsyncLoadState.Loaded(picks)
                                                                if (selectedPick?.pickId == pk.pickId) selectedPick = null
                                                                setStatus("Deleted pick.")
                                                            } else {
                                                                setStatus(del.exceptionOrNull()?.message ?: "Could not delete pick.", isError = true)
                                                            }
                                                        },
                                                    ) { Icon(Icons.Filled.Delete, contentDescription = "Delete pick") }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            if (pickDetailLoading) {
                                LinkpointLoadingState(layout = LinkpointLoadingLayout.Inline, label = "Loading pick details…")
                            }
                            selectedPick?.let { d ->
                                HorizontalDivider(color = cs.outlineVariant)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    if (d.snapshotId != Messages.NULL_UUID) {
                                        ProfileTexturePreview(
                                            host = host,
                                            textureId = d.snapshotId,
                                            contentDescription = "${d.name.ifBlank { "Pick" }} snapshot",
                                            modifier = Modifier.size(64.dp),
                                        )
                                    }
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        ThemedSectionTitle(d.name.ifBlank { "Pick Details" })
                                        Text(d.description.ifBlank { "(No description)" }, style = MaterialTheme.typography.bodySmall)
                                        if (d.simName.isNotBlank()) {
                                            Text(
                                                formatGlobalLocation(d.simName, d.posGlobalX, d.posGlobalY, d.posGlobalZ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = cs.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (isOwnProfile) {
                                        ThemedButton(
                                            onClick = {
                                                editingPickId = d.pickId
                                                pickTitleInput = d.name
                                                pickDescInput = d.description
                                                pickUseCurrentLoc = false
                                                showPickForm = true
                                                statusText = null
                                            },
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag("profile_pick_edit_btn"),
                                            variant = ThemedButtonVariant.OUTLINED,
                                        ) {
                                            Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text(stringResource(R.string.social_info_edit))
                                        }
                                    }
                                    if (d.simName.isNotBlank()) {
                                        val (lx, ly, lz) = globalToLocalCoords(d.posGlobalX, d.posGlobalY, d.posGlobalZ)
                                        ThemedButton(
                                            onClick = {
                                                onDismiss()
                                                host.teleportToLocation(d.simName, lx, ly, lz)
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag("profile_pick_teleport"),
                                        ) {
                                            Icon(Icons.Filled.TravelExplore, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(stringResource(R.string.social_profile_extras_teleport_to_pick))
                                        }
                                    }
                                }
                            }
                        }

                        ProfileTab.CLASSIFIEDS -> {
                            if (isOwnProfile) {
                                ThemedButton(
                                    onClick = {
                                        if (showAdForm) {
                                            showAdForm = false
                                            editingAdId = null
                                        } else {
                                            editingAdId = null
                                            adTitleInput = ""
                                            adDescInput = ""
                                            adFeeInput = "50"
                                            adCategory = ClassifiedCategory.SHOPPING
                                            adAutoRenew = false
                                            adMature = false
                                            adUseCurrentLoc = true
                                            showAdForm = true
                                        }
                                        statusText = null
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("profile_add_classified_toggle"),
                                    variant = ThemedButtonVariant.OUTLINED,
                                ) {
                                    Text(if (showAdForm) "Hide Ad Form" else "Create Classified Ad")
                                }
                                if (showAdForm) {
                                    val isEditingAd = editingAdId != null
                                    ThemedSectionTitle(if (isEditingAd) "Edit Classified Listing" else "New Classified Listing")
                                    ThemedTextField(
                                        value = adTitleInput,
                                        onValueChange = { adTitleInput = it.take(63) },
                                        label = { Text(stringResource(R.string.social_profile_extras_listing_title)) },
                                        singleLine = true,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .worldTextInputFocus(host.worldInput)
                                            .testTag("profile_classified_title_input"),
                                    )
                                    ThemedTextField(
                                        value = adDescInput,
                                        onValueChange = { adDescInput = it.take(512) },
                                        label = { Text(stringResource(R.string.social_profile_extras_description)) },
                                        minLines = 2,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .worldTextInputFocus(host.worldInput)
                                            .testTag("profile_classified_desc_input"),
                                    )
                                    ThemedTextField(
                                        value = adFeeInput,
                                        onValueChange = { raw ->
                                            adFeeInput = raw.filter(Char::isDigit).take(6)
                                            adFeeError = null
                                        },
                                        label = { Text(stringResource(R.string.social_profile_extras_weekly_listing_fee_l)) },
                                        isError = adFeeError != null,
                                        supportingText = adFeeError?.let { err -> { Text(err) } },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .worldTextInputFocus(host.worldInput)
                                            .linkpointFieldError(adFeeError)
                                            .testTag("profile_classified_fee_input"),
                                    )
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState())
                                            .selectableGroup(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        for (cat in ClassifiedCategory.entries) {
                                            ThemedHudChip(
                                                label = cat.label,
                                                selected = adCategory == cat,
                                                role = Role.RadioButton,
                                                onClick = { adCategory = cat },
                                                modifier = Modifier
                                                    .defaultMinSize(minHeight = 48.dp)
                                                    .testTag("profile_classified_cat_${cat.name.lowercase()}"),
                                            )
                                        }
                                    }
                                    ThemedSwitchRow(
                                        title = "Auto-renew weekly",
                                        checked = adAutoRenew,
                                        onCheckedChange = { adAutoRenew = it },
                                        modifier = Modifier.testTag("profile_classified_autorenew_switch"),
                                    )
                                    ThemedSwitchRow(
                                        title = "Mature content listing",
                                        checked = adMature,
                                        onCheckedChange = { adMature = it },
                                        modifier = Modifier.testTag("profile_classified_mature_switch"),
                                    )
                                    if (isEditingAd) {
                                        ThemedSwitchRow(
                                            title = "Set to current in-world location",
                                            summary = currentRegion?.name?.let { "Current region: $it" },
                                            checked = adUseCurrentLoc,
                                            onCheckedChange = { adUseCurrentLoc = it },
                                            modifier = Modifier.testTag("profile_classified_relocate_switch"),
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        ThemedButton(
                                            onClick = {
                                                val parsedFee = adFeeInput.toIntOrNull()
                                                if (parsedFee == null || parsedFee < 0) {
                                                    adFeeError = "Enter a valid non-negative L$ listing fee."
                                                    return@ThemedButton
                                                }
                                                adFeeError = null
                                                val targetAdId = editingAdId ?: UUID.randomUUID()
                                                val existing = selectedClassified?.takeIf { it.classifiedId == targetAdId }
                                                val preservedPos = if (isEditingAd && !adUseCurrentLoc && existing != null) {
                                                    Triple(existing.posGlobalX, existing.posGlobalY, existing.posGlobalZ)
                                                } else {
                                                    null
                                                }
                                                val flags = (if (adMature) ProfileFlagBits.CLASSIFIED_MATURE else 0) or
                                                    (if (adAutoRenew) ProfileFlagBits.CLASSIFIED_AUTO_RENEW else 0)
                                                val result = runCatching {
                                                    host.session.saveClassified(
                                                        name = adTitleInput,
                                                        description = adDescInput,
                                                        classifiedId = targetAdId,
                                                        priceForListing = parsedFee,
                                                        category = adCategory.id.toLong(),
                                                        classifiedFlags = flags,
                                                        posGlobal = preservedPos,
                                                        parcelId = if (preservedPos != null) existing?.parcelId else null,
                                                        snapshotId = existing?.snapshotId?.takeUnless { it == Messages.NULL_UUID },
                                                    )
                                                }
                                                if (result.isSuccess) {
                                                    val cid = result.getOrThrow()
                                                    val title = adTitleInput.trim().ifBlank { "Classified Ad" }
                                                    classifieds = if (classifieds.any { it.classifiedId == cid }) {
                                                        classifieds.map { if (it.classifiedId == cid) AvatarClassifiedSummary(cid, title) else it }
                                                    } else {
                                                        classifieds + AvatarClassifiedSummary(cid, title)
                                                    }
                                                    classifiedsState = if (classifieds.isEmpty()) AsyncLoadState.Empty() else AsyncLoadState.Loaded(classifieds)
                                                    if (existing != null) {
                                                        selectedClassified = existing.copy(
                                                            name = title,
                                                            description = adDescInput.trim(),
                                                            priceForListing = parsedFee,
                                                            category = adCategory.id,
                                                            flags = flags,
                                                        )
                                                    }
                                                    editingAdId = null
                                                    adTitleInput = ""
                                                    adDescInput = ""
                                                    showAdForm = false
                                                    setStatus(if (isEditingAd) "Updated classified listing." else "Published classified listing.")
                                                } else {
                                                    setStatus(result.exceptionOrNull()?.message ?: "Could not publish classified.", isError = true)
                                                }
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag("profile_save_classified_btn"),
                                        ) { Text(if (isEditingAd) "Update Classified" else "Publish Classified") }
                                        ThemedButton(
                                            onClick = {
                                                showAdForm = false
                                                editingAdId = null
                                            },
                                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                            variant = ThemedButtonVariant.TEXT,
                                        ) { Text(stringResource(R.string.social_info_cancel)) }
                                    }
                                }
                            }

                            LinkpointAsyncStateContainer(
                                state = classifiedsState,
                                modifier = Modifier.fillMaxWidth(),
                                loadingLabel = "Loading classifieds…",
                                loadingLayout = LinkpointLoadingLayout.Block,
                                emptyMessage = stringResource(R.string.social_profile_extras_no_classifieds_listed),
                                errorMessage = classifiedsLoadFailedMsg,
                                onRetry = { classifiedsLoadAttempt++ },
                                testTagPrefix = "profile_classifieds",
                            ) { loadedClassifieds ->
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    for (ad in loadedClassifieds) {
                                        Surface(
                                            shape = MaterialTheme.shapes.small,
                                            color = if (selectedClassified?.classifiedId == ad.classifiedId) {
                                                cs.primaryContainer.copy(alpha = 0.45f)
                                            } else {
                                                cs.surfaceContainerLow
                                            },
                                            border = BorderStroke(1.dp, cs.outlineVariant),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = 48.dp)
                                                .clickable(role = Role.Button) {
                                                    scope.launch {
                                                        classifiedDetailLoading = true
                                                        statusText = null
                                                        val detail = runCatching {
                                                            host.session.requestClassifiedDetail(ad.classifiedId)
                                                        }.getOrNull()
                                                        selectedClassified = detail
                                                        if (detail == null) {
                                                            setStatus("Could not load details for \"${ad.name.ifBlank { "Listing" }}\".", isError = true)
                                                        }
                                                        classifiedDetailLoading = false
                                                    }
                                                }
                                                .testTag("profile_classified_item_${ad.classifiedId}"),
                                        ) {
                                            Row(
                                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    ad.name.ifBlank { "Untitled Ad" },
                                                    Modifier.weight(1f),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                )
                                                if (isOwnProfile) {
                                                    IconButton(
                                                        onClick = {
                                                            val del = runCatching { host.session.deleteClassified(ad.classifiedId) }
                                                            if (del.isSuccess) {
                                                                classifieds = classifieds.filterNot { it.classifiedId == ad.classifiedId }
                                                                classifiedsState = if (classifieds.isEmpty()) AsyncLoadState.Empty() else AsyncLoadState.Loaded(classifieds)
                                                                if (selectedClassified?.classifiedId == ad.classifiedId) selectedClassified = null
                                                                setStatus("Deleted classified.")
                                                            } else {
                                                                setStatus(del.exceptionOrNull()?.message ?: "Could not delete classified.", isError = true)
                                                            }
                                                        },
                                                    ) { Icon(Icons.Filled.Delete, contentDescription = "Delete classified") }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            if (classifiedDetailLoading) {
                                LinkpointLoadingState(layout = LinkpointLoadingLayout.Inline, label = "Loading listing details…")
                            }
                            selectedClassified?.let { d ->
                                HorizontalDivider(color = cs.outlineVariant)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    if (d.snapshotId != Messages.NULL_UUID) {
                                        ProfileTexturePreview(
                                            host = host,
                                            textureId = d.snapshotId,
                                            contentDescription = "${d.name.ifBlank { "Classified" }} snapshot",
                                            modifier = Modifier.size(64.dp),
                                        )
                                    }
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        ThemedSectionTitle(d.name.ifBlank { "Classified Details" })
                                        Text(d.description.ifBlank { "(No description)" }, style = MaterialTheme.typography.bodySmall)
                                        Text(
                                            buildString {
                                                append(ClassifiedCategory.fromId(d.category).label)
                                                append(" · L$${d.priceForListing}")
                                                if (d.parcelName.isNotBlank()) append(" · ${d.parcelName}")
                                                if ((d.flags and ProfileFlagBits.CLASSIFIED_AUTO_RENEW) != 0) append(" · Auto-renew")
                                                if ((d.flags and ProfileFlagBits.CLASSIFIED_MATURE) != 0) append(" · Mature")
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = cs.onSurfaceVariant,
                                        )
                                        if (d.simName.isNotBlank()) {
                                            Text(
                                                formatGlobalLocation(d.simName, d.posGlobalX, d.posGlobalY, d.posGlobalZ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = cs.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (isOwnProfile) {
                                        ThemedButton(
                                            onClick = {
                                                editingAdId = d.classifiedId
                                                adTitleInput = d.name
                                                adDescInput = d.description
                                                adFeeInput = d.priceForListing.toString()
                                                adCategory = ClassifiedCategory.fromId(d.category)
                                                adAutoRenew = (d.flags and ProfileFlagBits.CLASSIFIED_AUTO_RENEW) != 0
                                                adMature = (d.flags and ProfileFlagBits.CLASSIFIED_MATURE) != 0
                                                adUseCurrentLoc = false
                                                showAdForm = true
                                                statusText = null
                                            },
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag("profile_classified_edit_btn"),
                                            variant = ThemedButtonVariant.OUTLINED,
                                        ) {
                                            Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text(stringResource(R.string.social_info_edit))
                                        }
                                    }
                                    if (d.simName.isNotBlank()) {
                                        val (lx, ly, lz) = globalToLocalCoords(d.posGlobalX, d.posGlobalY, d.posGlobalZ)
                                        ThemedButton(
                                            onClick = {
                                                onDismiss()
                                                host.teleportToLocation(d.simName, lx, ly, lz)
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag("profile_classified_teleport"),
                                        ) {
                                            Icon(Icons.Filled.TravelExplore, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(stringResource(R.string.social_profile_extras_teleport_to_listing))
                                        }
                                    }
                                }
                            }
                        }

                        ProfileTab.NOTES -> {
                            LinkpointAsyncStateContainer(
                                state = notesState,
                                modifier = Modifier.fillMaxWidth(),
                                loadingLabel = "Loading notes…",
                                loadingLayout = LinkpointLoadingLayout.Block,
                                errorMessage = notesLoadFailedMsg,
                                onRetry = { notesLoadAttempt++ },
                                testTagPrefix = "profile_notes",
                            ) { _ ->
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    val notesDirty = notes != savedNotes
                                    ThemedTextField(
                                        value = notes,
                                        onValueChange = { notes = it.take(1023) },
                                        label = { Text(stringResource(R.string.social_profile_extras_private_grid_notes_1023, notes.length)) },
                                        supportingText = {
                                            Text(
                                                if (notesDirty) {
                                                    "Unsaved changes · visible only to you"
                                                } else {
                                                    "Private notes stored on the grid (visible only to you)"
                                                },
                                            )
                                        },
                                        minLines = 4,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .worldTextInputFocus(host.worldInput)
                                            .testTag("profile_notes_input"),
                                    )
                                    ThemedButton(
                                        onClick = {
                                            val result = runCatching { host.session.updateAvatarNotes(id, notes) }
                                            if (result.isSuccess) {
                                                savedNotes = notes
                                                notesState = AsyncLoadState.Loaded(notes)
                                                setStatus("Saved notes to grid.")
                                            } else {
                                                setStatus(result.exceptionOrNull()?.message ?: "Could not save notes.", isError = true)
                                            }
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("profile_save_notes_btn"),
                                    ) { Text(stringResource(R.string.social_profile_extras_save_notes)) }
                                }
                            }
                        }
                    }
                }

                // Resident quick actions bar (desktop parity: IM, Pay L$, Offer TP, Add Friend, Block/Unblock)
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!isOwnProfile) {
                        onSendIm?.let { imAction ->
                            ThemedButton(
                                onClick = imAction,
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("profile_im_btn"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("IM")
                            }
                        }
                        onPayResident?.let { payAction ->
                            ThemedButton(
                                onClick = payAction,
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("profile_pay_btn"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Icon(Icons.Filled.AttachMoney, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text(stringResource(R.string.social_people_pay_l))
                            }
                        }
                        ThemedButton(
                            onClick = {
                                val res = runCatching { host.session.offerTeleport(id) }
                                if (res.isSuccess) {
                                    setStatus("Sent teleport offer to $resolvedTitle.")
                                } else {
                                    setStatus(res.exceptionOrNull()?.message ?: "Could not send teleport offer.", isError = true)
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("profile_offer_tp_btn"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Icon(Icons.Filled.FlightTakeoff, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.social_profile_extras_offer_tp))
                        }
                        if (!isFriend) {
                            ThemedButton(
                                onClick = {
                                    val res = runCatching { host.session.sendFriendRequest(id) }
                                    if (res.isSuccess) {
                                        setStatus("Sent friend request to $resolvedTitle.")
                                    } else {
                                        setStatus(res.exceptionOrNull()?.message ?: "Could not send friend request.", isError = true)
                                    }
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("profile_add_friend_btn"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Icon(Icons.Filled.PersonAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.social_profile_extras_add_friend))
                            }
                        }
                        ThemedButton(
                            onClick = {
                                val res = runCatching {
                                    if (isBlocked) {
                                        host.session.unmuteEntity(id, resolvedTitle)
                                    } else {
                                        host.session.muteEntity(id, resolvedTitle, isObject = false)
                                    }
                                }
                                if (res.isSuccess) {
                                    setStatus(if (isBlocked) "Unblocked $resolvedTitle." else "Blocked $resolvedTitle.")
                                } else {
                                    setStatus(res.exceptionOrNull()?.message ?: "Could not update block status.", isError = true)
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("profile_block_btn"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Icon(Icons.Filled.Block, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (isBlocked) "Unblock" else "Block")
                        }
                        ThemedButton(
                            onClick = {
                                host.openAbuseReport(
                                    ViewerHost.AbuseReportTarget(
                                        abuserId = id,
                                        abuserName = resolvedTitle,
                                    ),
                                )
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("profile_report_abuse_btn"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Icon(Icons.Filled.Flag, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.report_abuse_title))
                        }
                    }
                    ThemedButton(
                        onClick = onDismiss,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("profile_close_btn"),
                        variant = ThemedButtonVariant.TEXT,
                    ) { Text(stringResource(R.string.social_info_close)) }
                }
            }
        }
    }

    if (showEditDisplayName) {
        EditDisplayNameDialog(
            host = host,
            currentAvatarName = avatarNameEntry,
            onUpdated = { updatedName ->
                showEditDisplayName = false
                setStatus(context.getString(R.string.social_profile_display_name_updated, updatedName))
            },
            onDismiss = { showEditDisplayName = false },
        )
    }

    activeTexturePickerSlot?.let { slot ->
        InventoryTexturePickerDialog(
            host = host,
            slot = slot,
            onSelectTexture = { selectedUuid ->
                val value = selectedUuid?.toString().orEmpty()
                if (slot == ProfilePortraitSlot.SECOND_LIFE) {
                    editImageId = value
                    slImageUuidError = null
                } else {
                    editFlImageId = value
                    flImageUuidError = null
                }
                activeTexturePickerSlot = null
            },
            onDismiss = { activeTexturePickerSlot = null },
        )
    }

    inspectedGroup?.let { group ->
        ProfileGroupInspectorDialog(
            host = host,
            group = group,
            onDismiss = { inspectedGroup = null },
        )
    }
}

@Composable
private fun ProfilePortraitEditCard(
    host: ViewerHost,
    title: String,
    textureId: UUID?,
    pickTag: String,
    clearTag: String,
    onPick: () -> Unit,
    onClear: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.small,
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProfileTexturePreview(
                host = host,
                textureId = textureId,
                contentDescription = title,
                isAvatarPortrait = true,
                modifier = Modifier.size(64.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                )
                if (textureId == null) {
                    Text(
                        text = stringResource(R.string.social_profile_portrait_not_set),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ThemedButton(
                        onClick = onPick,
                        variant = ThemedButtonVariant.TONAL,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag(pickTag),
                    ) {
                        Text(
                            text = stringResource(R.string.social_profile_portrait_change),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    if (textureId != null) {
                        ThemedButton(
                            onClick = onClear,
                            variant = ThemedButtonVariant.TEXT,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag(clearTag),
                        ) {
                            Text(
                                text = stringResource(R.string.social_profile_portrait_clear),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }
        }
    }
}
