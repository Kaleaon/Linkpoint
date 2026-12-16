package app.linkpoint.viewer.ui

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.linkpoint.core.model.ParcelAccessEntry
import app.linkpoint.core.model.ParcelFlags
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.model.ParcelLandingType
import app.linkpoint.core.model.ParcelObjectOwner
import app.linkpoint.core.model.ParcelUpdateFlags
import app.linkpoint.core.model.TerraformAction
import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.audio.StreamStatus
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCheckboxRow
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedEntityIconButton
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedLinearTrack
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointFieldError
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

// Uses ResidentPicker.kt helpers (resolveResidentDisplayName falls back to "Loading resident...").

private enum class ParcelAdminTab(
    val label: String,
) {
    GENERAL("General"),
    MEDIA("Media"),
    PERMISSIONS("Options"),
    OBJECTS("Objects"),
    ACCESS("Access & Return"),
    TERRAFORM("Terraform"),
    ESTATE("Land & Estate"),
}

internal data class ParcelAccessValidation(
    val agentId: UUID? = null,
    val searchError: String? = null,
    val uuidError: String? = null,
)

internal fun validateParcelAccessInput(
    selectedResident: ResidentSuggestion?,
    showUuidFallback: Boolean,
    uuidText: String,
): ParcelAccessValidation {
    val resolvedId = selectedResident?.agentId ?: parseFallbackUuid(uuidText)
    if (resolvedId != null) {
        return ParcelAccessValidation(agentId = resolvedId)
    }
    return if (showUuidFallback && uuidText.isNotBlank()) {
        ParcelAccessValidation(
            uuidError = "Enter a valid resident UUID (e.g. 00000000-0000-0000-0000-000000000000).",
        )
    } else {
        ParcelAccessValidation(
            searchError = "Search and select a resident first.",
        )
    }
}

/**
 * Full Land / Parcel Administration & Terraform tool, adapted to all 6 Linkpoint layout packs.
 */
@Composable
fun ParcelAdminScreen(host: ViewerHost) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val parcel by host.session.parcel.collectAsState()
    val region by host.session.region.collectAsState()
    val groups by host.session.groups.collectAsState()
    val estateCovenant by host.session.estateCovenant.collectAsState()
    val allowedList by host.session.parcelAllowedList.collectAsState()
    val bannedList by host.session.parcelBannedList.collectAsState()
    val objectOwners by host.session.parcelObjectOwners.collectAsState()
    val agentPosition by host.session.agentPosition.collectAsState()
    val audioState by host.parcelAudio.state.collectAsState()
    val audioSettings by host.audioSettings.collectAsState()
    val knownNames by host.session.knownNames.collectAsState()
    val nearbyAvatars by host.session.nearby.collectAsState()
    val friends by host.session.friends.collectAsState()
    val gridSearch by host.session.gridSearch.collectAsState()
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_PARCEL] ?: "general"
    val activeTab = when (activeSubView) {
        "media" -> ParcelAdminTab.MEDIA
        "permissions" -> ParcelAdminTab.PERMISSIONS
        "objects" -> ParcelAdminTab.OBJECTS
        "access" -> ParcelAdminTab.ACCESS
        "terraform" -> ParcelAdminTab.TERRAFORM
        "estate" -> ParcelAdminTab.ESTATE
        else -> ParcelAdminTab.GENERAL
    }
    val p = parcel
    val canManage =
        remember(p, groups, estateCovenant, host.session.selfId) {
            p != null && host.session.canManageParcel(p)
        }

    var name by remember(p?.localId, p?.name) { mutableStateOf(p?.name.orEmpty()) }
    var description by remember(p?.localId, p?.description) { mutableStateOf(p?.description.orEmpty()) }
    var musicUrl by remember(p?.localId, p?.musicUrl) { mutableStateOf(p?.musicUrl.orEmpty()) }
    var mediaUrl by remember(p?.localId, p?.mediaUrl) { mutableStateOf(p?.mediaUrl.orEmpty()) }
    var flags by remember(p?.localId, p?.parcelFlags) { mutableLongStateOf(p?.parcelFlags ?: 0L) }
    var landingType by remember(p?.localId, p?.landingType) {
        mutableStateOf(ParcelLandingType.fromCode(p?.landingType ?: 0))
    }
    var landingLocation by remember(p?.localId, p?.userLocation) {
        mutableStateOf(p?.userLocation ?: Vec3.ZERO)
    }
    var landingLookAt by remember(p?.localId, p?.userLookAt) {
        mutableStateOf(p?.userLookAt ?: Vec3(1f, 0f, 0f))
    }
    var autoReturnText by remember(p?.localId, p?.otherCleanTime) {
        mutableStateOf((p?.otherCleanTime ?: 0).toString())
    }
    var autoReturnError by remember { mutableStateOf<String?>(null) }
    var selectedOwnerIds by remember(p?.localId) { mutableStateOf<Set<UUID>>(emptySet()) }
    var residentQuery by remember { mutableStateOf("") }
    var addUuidText by remember { mutableStateOf("") }
    var showUuidFallback by remember { mutableStateOf(false) }
    var selectedResident by remember { mutableStateOf<ResidentSuggestion?>(null) }
    var residentSearchError by remember { mutableStateOf<String?>(null) }
    var addUuidError by remember { mutableStateOf<String?>(null) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var pendingReturnType by remember { mutableStateOf<Long?>(null) }
    var pendingReturnSelectedIds by remember { mutableStateOf<List<UUID>?>(null) }

    var terraformAction by remember { mutableStateOf(TerraformAction.FLATTEN) }
    var brushSize by remember { mutableIntStateOf(1) }
    var brushRadius by remember { mutableFloatStateOf(4f) }

    fun awaitParcelConfirmation(
        revBefore: Long,
        confirmedMessageRes: Int,
    ) {
        saving = true
        statusText = ctx.getString(R.string.settings_parcel_admin_saving_changes)
        scope.launch {
            try {
                val confirmed =
                    withTimeoutOrNull(5_000L) {
                        host.session.parcelPropertiesRevision.first { it > revBefore }
                    }
                statusText =
                    if (confirmed != null) {
                        ctx.getString(confirmedMessageRes)
                    } else {
                        ctx.getString(R.string.settings_parcel_admin_save_timeout)
                    }
            } catch (e: CancellationException) {
                throw e
            } finally {
                saving = false
            }
        }
    }

    fun saveParcelProperties(
        updateFlags: Long,
        confirmedMessageRes: Int,
        overrideLandingLocation: Vec3 = p?.userLocation ?: Vec3.ZERO,
        overrideLandingLookAt: Vec3 = p?.userLookAt ?: Vec3(1f, 0f, 0f),
        overrideLandingType: Int = p?.landingType ?: 0,
    ) {
        if (!canManage) {
            statusText = ctx.getString(R.string.settings_parcel_admin_not_authorized)
            return
        }
        val revBefore = host.session.parcelPropertiesRevision.value
        val sent =
            host.session.updateParcelProperties(
                name = name,
                description = description,
                musicUrl = musicUrl,
                mediaUrl = mediaUrl,
                parcelFlags = flags,
                updateFlags = updateFlags,
                userLocation = overrideLandingLocation,
                userLookAt = overrideLandingLookAt,
                landingType = overrideLandingType,
            )
        if (!sent) {
            statusText = ctx.getString(R.string.settings_parcel_admin_not_authorized)
            return
        }
        awaitParcelConfirmation(revBefore, confirmedMessageRes)
    }

    fun applyAutoReturnTimer() {
        if (!canManage) {
            statusText = ctx.getString(R.string.settings_parcel_admin_not_authorized)
            return
        }
        val minutes = autoReturnText.trim().toIntOrNull()?.takeIf { it >= 0 }
        if (minutes == null) {
            autoReturnError = ctx.getString(R.string.settings_parcel_admin_auto_return_invalid)
            return
        }
        autoReturnError = null
        val revBefore = host.session.parcelPropertiesRevision.value
        if (!host.session.setParcelAutoReturn(minutes)) {
            statusText = ctx.getString(R.string.settings_parcel_admin_not_authorized)
            return
        }
        awaitParcelConfirmation(revBefore, R.string.settings_parcel_admin_auto_return_confirmed)
    }

    DisposableEffect(host.worldInput) {
        onDispose {
            host.worldInput.textInputFocused = false
        }
    }

    LaunchedEffect(activeTab, p?.localId) {
        if (p != null && p.localId >= 0) {
            when (activeTab) {
                ParcelAdminTab.ACCESS -> {
                    val _ = runCatching { host.session.requestParcelAccessLists() }
                }

                ParcelAdminTab.OBJECTS -> {
                    val _ = runCatching { host.session.requestParcelObjectOwners() }
                }

                else -> Unit
            }
        }
    }

    LaunchedEffect(objectOwners) {
        val validIds = objectOwners.map { it.ownerId }.toSet()
        if (selectedOwnerIds.any { it !in validIds }) {
            selectedOwnerIds = selectedOwnerIds.intersect(validIds)
        }
    }

    LaunchedEffect(p?.ownerId, allowedList, bannedList) {
        val ids =
            buildList {
                p?.ownerId?.takeIf { it != Messages.NULL_UUID }?.let(::add)
                allowedList.forEach { if (it.name.isBlank()) add(it.agentId) }
                bannedList.forEach { if (it.name.isBlank()) add(it.agentId) }
            }
        if (ids.isNotEmpty()) {
            host.session.requestAvatarNames(ids)
        }
    }

    LaunchedEffect(activeTab, residentQuery) {
        if (activeTab == ParcelAdminTab.ACCESS) {
            val trimmed = residentQuery.trim()
            if (trimmed.length >= 2) {
                delay(250)
                host.session.searchPeople(trimmed)
            }
        }
    }

    Box(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.TopCenter) {
        ThemedToolPanel(
            title = p?.name?.ifBlank { "Parcel Admin" } ?: "Land & Parcel",
            subtitle =
            "Region: ${region?.name ?: "—"} · ${p?.areaSqm ?: 0} m² · " +
                "Prims ${p?.totalPrims ?: "—"}/${p?.maxPrims ?: "—"}",
            modifier = Modifier.fillMaxSize().widthIn(max = 760.dp).testTag("parcel_admin_screen"),
        ) {
            if (p == null) {
                Text(
                    stringResource(R.string.settings_parcel_admin_waiting_for_parcel_data_from),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.linkpointPoliteStatus(),
                )
                return@ThemedToolPanel
            }

            if (!canManage) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth().testTag("parcel_readonly_banner"),
                ) {
                    Text(
                        text = stringResource(R.string.settings_parcel_admin_readonly_notice),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }

            statusText?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.linkpointPoliteStatus(),
                )
            }

            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (activeTab) {
                    ParcelAdminTab.GENERAL -> {
                        // Visual prim usage meter card (aligned with Stitch Parcel cockpit mockup)
                        val primFraction = computePrimUsageFraction(p.totalPrims, p.maxPrims)
                        val cs = MaterialTheme.colorScheme
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = cs.surfaceContainerLow,
                            border = BorderStroke(1.dp, cs.outlineVariant),
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag("parcel_prim_usage_card"),
                        ) {
                            Column(
                                modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text =
                                        stringResource(
                                            R.string.parcel_prim_usage_label,
                                            p.totalPrims?.toString() ?: "—",
                                            p.maxPrims?.toString() ?: "—",
                                        ),
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = cs.onSurface,
                                    )
                                    Text(
                                        text = stringResource(R.string.parcel_area_sqm_label, p.areaSqm.toString()),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = cs.onSurfaceVariant,
                                    )
                                }
                                ThemedLinearTrack(
                                    progress = primFraction,
                                    fillColor = if (primFraction >= 0.90f) cs.error else cs.primary,
                                    modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .testTag("parcel_prim_usage_meter"),
                                )
                            }
                        }

                        ThemedSectionTitle(stringResource(R.string.settings_parcel_admin_details_section_title))
                        val ownerLabel =
                            p.ownerId?.takeIf { it != Messages.NULL_UUID }?.let { oid ->
                                resolveResidentDisplayName(knownNames[oid], "Loading resident...")
                            } ?: "—"
                        Text(
                            stringResource(R.string.settings_parcel_admin_owner_uuid, ownerLabel),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        ThemedTextField(
                            value = name,
                            onValueChange = { if (canManage) name = it },
                            readOnly = !canManage,
                            label = { Text(stringResource(R.string.settings_parcel_admin_parcel_name)) },
                            singleLine = true,
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .worldTextInputFocus(host.worldInput)
                                .testTag("parcel_name_input"),
                        )
                        ThemedTextField(
                            value = description,
                            onValueChange = { if (canManage) description = it },
                            readOnly = !canManage,
                            label = { Text(stringResource(R.string.settings_parcel_admin_description)) },
                            minLines = 2,
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .worldTextInputFocus(host.worldInput),
                        )
                        ThemedButton(
                            onClick = {
                                saveParcelProperties(
                                    updateFlags = ParcelUpdateFlags.GENERAL,
                                    confirmedMessageRes = R.string.settings_parcel_admin_saved_confirmed,
                                )
                            },
                            enabled = canManage && !saving,
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(
                                    minHeight = 48.dp,
                                ).testTag("parcel_save_general"),
                        ) {
                            Text(stringResource(R.string.settings_parcel_admin_save_parcel_changes))
                        }
                    }

                    ParcelAdminTab.MEDIA -> {
                        val cs = MaterialTheme.colorScheme
                        val look = LocalLinkpointLook.current
                        val isMusicActive =
                            audioSettings.musicOn && (
                                audioState.music == StreamStatus.PLAYING ||
                                    audioState.music == StreamStatus.PREPARING ||
                                    !audioState.activeMusicUrl.isNullOrBlank()
                                )
                        val streamDisplayName =
                            audioState.musicMeta.nowPlaying?.takeIf { it.isNotBlank() }
                                ?: audioState.musicMeta.station?.takeIf { it.isNotBlank() }
                                ?: audioState.activeMusicUrl?.takeIf { it.isNotBlank() }
                                ?: p.musicUrl.takeIf { it.isNotBlank() }
                                ?: stringResource(R.string.parcel_audio_no_stream)
                        val externalMediaUrl = validatedExternalParcelMediaUrl(mediaUrl)

                        Surface(
                            shape = look.cardShape,
                            color = look.cardSurface,
                            border = look.cardBorder ?: BorderStroke(1.dp, cs.outlineVariant),
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag("parcel_audio_stream_card"),
                        ) {
                            Column(
                                modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Surface(
                                            shape = look.chipShape,
                                            color = cs.surfaceContainer,
                                            border = BorderStroke(1.dp, cs.outlineVariant),
                                            modifier = Modifier.size(40.dp),
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    imageVector = Icons.Filled.MusicNote,
                                                    contentDescription = null,
                                                    tint = cs.primary,
                                                )
                                            }
                                        }
                                        Text(
                                            text = streamDisplayName,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    ThemedButton(
                                        onClick = {
                                            if (isMusicActive) {
                                                host.setAudio { it.copy(musicOn = false) }
                                            } else {
                                                if (musicUrl.isNotBlank() && musicUrl != p.musicUrl) {
                                                    host.parcelAudio.setCustomMusicUrl(musicUrl)
                                                }
                                                host.setAudio { it.copy(musicOn = true, masterMuted = false) }
                                                host.parcelAudio.reconnectMusic()
                                            }
                                        },
                                        modifier =
                                        Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("parcel_audio_play_stop"),
                                    ) {
                                        Icon(
                                            imageVector =
                                            if (isMusicActive) {
                                                Icons.Filled.Stop
                                            } else {
                                                Icons.Filled.PlayArrow
                                            },
                                            contentDescription = null,
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            stringResource(
                                                if (isMusicActive) {
                                                    R.string.parcel_audio_stop
                                                } else {
                                                    R.string.parcel_audio_play
                                                },
                                            ),
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                        contentDescription = stringResource(R.string.parcel_audio_volume_label),
                                        tint = cs.onSurfaceVariant,
                                    )
                                    ThemedLabeledSlider(
                                        label = stringResource(R.string.parcel_audio_volume_label),
                                        value = audioSettings.musicVolume,
                                        onValueChange = { v ->
                                            host.setAudio { it.copy(musicVolume = v, masterMuted = false) }
                                        },
                                        modifier = Modifier.weight(1f),
                                        sliderModifier = Modifier.testTag("parcel_audio_volume_slider"),
                                        valueRange = 0f..1f,
                                        unit = SliderValueUnit.PERCENT,
                                        showHeader = true,
                                    )
                                }
                            }
                        }

                        ThemedTextField(
                            value = musicUrl,
                            onValueChange = { if (canManage) musicUrl = it },
                            readOnly = !canManage,
                            label = { Text(stringResource(R.string.settings_parcel_admin_parcel_music_stream_url)) },
                            singleLine = true,
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .worldTextInputFocus(host.worldInput)
                                .testTag("parcel_music_url_input"),
                        )
                        ThemedTextField(
                            value = mediaUrl,
                            onValueChange = { if (canManage) mediaUrl = it },
                            readOnly = !canManage,
                            label = { Text(stringResource(R.string.settings_parcel_admin_parcel_media_url)) },
                            singleLine = true,
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .worldTextInputFocus(host.worldInput)
                                .testTag("parcel_media_url_input"),
                        )
                        ThemedButton(
                            onClick = {
                                val safeUrl = validatedExternalParcelMediaUrl(mediaUrl)
                                if (safeUrl != null) {
                                    val _ =
                                        runCatching {
                                            ctx.startActivity(
                                                Intent(
                                                    Intent.ACTION_VIEW,
                                                    safeUrl.toUri(),
                                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                            )
                                        }
                                }
                            },
                            enabled = externalMediaUrl != null,
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("parcel_open_shared_media"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.settings_parcel_admin_open_shared_media))
                        }
                        ThemedButton(
                            onClick = {
                                saveParcelProperties(
                                    updateFlags = ParcelUpdateFlags.MUSIC_URL or ParcelUpdateFlags.MEDIA_URL,
                                    confirmedMessageRes = R.string.settings_parcel_admin_saved_confirmed,
                                )
                            },
                            enabled = canManage && !saving,
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("parcel_save_media"),
                        ) {
                            Text(stringResource(R.string.settings_parcel_admin_save_parcel_changes))
                        }
                    }

                    ParcelAdminTab.PERMISSIONS -> {
                        val cs = MaterialTheme.colorScheme
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = cs.surfaceContainerLow,
                            border = BorderStroke(1.dp, cs.outlineVariant),
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag("parcel_landing_card"),
                        ) {
                            Column(
                                modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ThemedSectionTitle(stringResource(R.string.settings_parcel_admin_landing_title))
                                Row(
                                    modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                        .selectableGroup(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    ThemedChip(
                                        selected = landingType == ParcelLandingType.NONE,
                                        enabled = canManage,
                                        onClick = { if (canManage) landingType = ParcelLandingType.NONE },
                                        label = {
                                            Text(stringResource(R.string.settings_parcel_admin_landing_blocked))
                                        },
                                        modifier = Modifier.testTag("parcel_landing_blocked"),
                                    )
                                    ThemedChip(
                                        selected = landingType == ParcelLandingType.LANDING_POINT,
                                        enabled = canManage,
                                        onClick = { if (canManage) landingType = ParcelLandingType.LANDING_POINT },
                                        label = {
                                            Text(stringResource(R.string.settings_parcel_admin_landing_point))
                                        },
                                        modifier = Modifier.testTag("parcel_landing_point"),
                                    )
                                    ThemedChip(
                                        selected = landingType == ParcelLandingType.DIRECT,
                                        enabled = canManage,
                                        onClick = { if (canManage) landingType = ParcelLandingType.DIRECT },
                                        label = {
                                            Text(stringResource(R.string.settings_parcel_admin_landing_anywhere))
                                        },
                                        modifier = Modifier.testTag("parcel_landing_anywhere"),
                                    )
                                }
                                val hasLandingPoint =
                                    landingLocation.x != 0f || landingLocation.y != 0f || landingLocation.z != 0f
                                Text(
                                    text =
                                    if (hasLandingPoint) {
                                        stringResource(
                                            R.string.settings_parcel_admin_landing_coords,
                                            LocaleFormatters.formatDecimal(landingLocation.x, decimals = 1),
                                            LocaleFormatters.formatDecimal(landingLocation.y, decimals = 1),
                                            LocaleFormatters.formatDecimal(landingLocation.z, decimals = 1),
                                        )
                                    } else {
                                        stringResource(R.string.settings_parcel_admin_landing_not_set)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    modifier = Modifier.testTag("parcel_landing_coords"),
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ThemedButton(
                                        onClick = {
                                            val pos = agentPosition
                                            if (pos == null) {
                                                statusText =
                                                    ctx.getString(
                                                        R.string.settings_parcel_admin_landing_position_unavailable,
                                                    )
                                            } else {
                                                landingLocation = pos
                                                landingLookAt = host.session.currentAvatarLookAt()
                                                if (landingType == ParcelLandingType.NONE) {
                                                    landingType = ParcelLandingType.LANDING_POINT
                                                }
                                            }
                                        },
                                        enabled = canManage,
                                        variant = ThemedButtonVariant.OUTLINED,
                                        modifier =
                                        Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("parcel_landing_set_here"),
                                    ) {
                                        Text(stringResource(R.string.settings_parcel_admin_landing_set_here))
                                    }
                                    ThemedButton(
                                        onClick = {
                                            landingLocation = Vec3.ZERO
                                            landingLookAt = Vec3(1f, 0f, 0f)
                                        },
                                        enabled = canManage,
                                        variant = ThemedButtonVariant.OUTLINED,
                                        modifier =
                                        Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("parcel_landing_clear"),
                                    ) {
                                        Text(stringResource(R.string.settings_parcel_admin_landing_clear))
                                    }
                                }
                                ThemedButton(
                                    onClick = {
                                        saveParcelProperties(
                                            updateFlags = ParcelUpdateFlags.LANDING,
                                            confirmedMessageRes = R.string.settings_parcel_admin_landing_confirmed,
                                            overrideLandingLocation = landingLocation,
                                            overrideLandingLookAt = landingLookAt,
                                            overrideLandingType = landingType.code,
                                        )
                                    },
                                    enabled = canManage && !saving,
                                    modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("parcel_landing_apply"),
                                ) {
                                    Text(stringResource(R.string.settings_parcel_admin_landing_apply))
                                }
                            }
                        }

                        ThemedSectionTitle("Parcel Rights & Flags")
                        val flagDefs =
                            listOf(
                                ParcelFlags.ALLOW_FLY to "Allow Flying",
                                ParcelFlags.CREATE_OBJECTS to "Allow Anyone to Build",
                                ParcelFlags.CREATE_GROUP_OBJECTS to "Allow Group to Build",
                                ParcelFlags.ALLOW_ALL_OBJECT_ENTRY to "Allow Object Entry",
                                ParcelFlags.ALLOW_OTHER_SCRIPTS to "Allow Scripts (Everyone)",
                                ParcelFlags.ALLOW_GROUP_SCRIPTS to "Allow Group Scripts",
                                ParcelFlags.ALLOW_LANDMARK to "Allow Creating Landmarks",
                                ParcelFlags.ALLOW_VOICE_CHAT to "Enable Parcel Voice",
                                ParcelFlags.RESTRICT_PUSHOBJECT to "Restrict Push",
                                ParcelFlags.ALLOW_DAMAGE to "Allow Damage (Combat)",
                                ParcelFlags.USE_ACCESS_LIST to "Restrict Access to Allowed List",
                                ParcelFlags.USE_BAN_LIST to "Enforce Ban List",
                            )
                        for ((bit, label) in flagDefs) {
                            val checked = (flags and bit) != 0L
                            ThemedSwitchRow(
                                title = label,
                                checked = checked,
                                onCheckedChange = { on ->
                                    if (canManage) {
                                        flags = if (on) (flags or bit) else (flags and bit.inv())
                                    }
                                },
                                enabled = canManage,
                            )
                        }
                        ThemedButton(
                            onClick = {
                                saveParcelProperties(
                                    updateFlags = ParcelUpdateFlags.OPTIONS_FLAGS,
                                    confirmedMessageRes = R.string.settings_parcel_admin_permissions_confirmed,
                                )
                            },
                            enabled = canManage && !saving,
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(
                                    minHeight = 48.dp,
                                ).testTag("parcel_save_flags"),
                        ) {
                            Text(stringResource(R.string.settings_parcel_admin_apply_permissions))
                        }
                    }

                    ParcelAdminTab.OBJECTS -> {
                        ParcelObjectsSection(
                            parcel = p,
                            host = host,
                            canManage = canManage,
                            saving = saving,
                            autoReturnText = autoReturnText,
                            autoReturnError = autoReturnError,
                            onAutoReturnTextChange = {
                                if (canManage) {
                                    autoReturnText = it
                                    autoReturnError = null
                                }
                            },
                            onApplyAutoReturn = { applyAutoReturnTimer() },
                            objectOwners = objectOwners,
                            knownNames = knownNames,
                            selectedOwnerIds = selectedOwnerIds,
                            onToggleOwner = { ownerId, checked ->
                                if (canManage) {
                                    selectedOwnerIds =
                                        if (checked) {
                                            selectedOwnerIds + ownerId
                                        } else {
                                            selectedOwnerIds - ownerId
                                        }
                                }
                            },
                            onRefreshOwners = {
                                val _ = runCatching { host.session.requestParcelObjectOwners() }
                            },
                            onRequestReturnSelected = {
                                if (canManage && selectedOwnerIds.isNotEmpty()) {
                                    pendingReturnSelectedIds = selectedOwnerIds.toList()
                                }
                            },
                            onRequestReturnOthers = { pendingReturnType = 8L },
                            onRequestReturnGroup = { pendingReturnType = 4L },
                        )
                    }

                    ParcelAdminTab.ACCESS -> {
                        ThemedSectionTitle("Allowed & Banned Residents")
                        ThemedTextField(
                            value = residentQuery,
                            onValueChange = {
                                if (canManage) {
                                    residentQuery = it
                                    selectedResident = null
                                    residentSearchError = null
                                }
                            },
                            readOnly = !canManage,
                            label = { Text(stringResource(R.string.settings_parcel_admin_resident_uuid_to_add)) },
                            isError = residentSearchError != null,
                            supportingText = residentSearchError?.let { err -> { Text(err) } },
                            singleLine = true,
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .worldTextInputFocus(host.worldInput)
                                .linkpointFieldError(residentSearchError)
                                .testTag("parcel_resident_search_input"),
                        )
                        val suggestions =
                            remember(
                                residentQuery,
                                gridSearch.people,
                                nearbyAvatars,
                                friends,
                                knownNames,
                                host.session.selfId,
                            ) {
                                buildResidentSuggestions(
                                    query = residentQuery,
                                    directoryPeople = gridSearch.people,
                                    nearbyAvatars = nearbyAvatars,
                                    friends = friends,
                                    knownNames = knownNames,
                                    selfId = host.session.selfId,
                                ).take(8)
                            }
                        for (suggestion in suggestions) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Column(
                                    Modifier
                                        .weight(1f)
                                        .clickable(role = Role.Button) {
                                            selectedResident = suggestion
                                            residentSearchError = null
                                            addUuidError = null
                                        }.testTag("parcel_resident_suggestion_${suggestion.agentId}"),
                                ) {
                                    Text(suggestion.name, style = MaterialTheme.typography.bodySmall)
                                    Text(
                                        suggestion.source,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                ThemedButton(
                                    onClick = {
                                        if (host.session.updateParcelAccessList(
                                                false,
                                                (
                                                    allowedList +
                                                        ParcelAccessEntry(suggestion.agentId, name = suggestion.name)
                                                    ).distinctBy { it.agentId },
                                            )
                                        ) {
                                            selectedResident = null
                                            residentSearchError = null
                                            addUuidError = null
                                            statusText = "Requested adding ${suggestion.name} to Allowed list."
                                        } else {
                                            statusText = ctx.getString(R.string.settings_parcel_admin_not_authorized)
                                        }
                                    },
                                    enabled = canManage,
                                    variant = ThemedButtonVariant.OUTLINED,
                                ) { Text(stringResource(R.string.settings_parcel_admin_add_allowed)) }
                                ThemedButton(
                                    onClick = {
                                        if (host.session.updateParcelAccessList(
                                                true,
                                                (
                                                    bannedList +
                                                        ParcelAccessEntry(suggestion.agentId, name = suggestion.name)
                                                    ).distinctBy { it.agentId },
                                            )
                                        ) {
                                            selectedResident = null
                                            residentSearchError = null
                                            addUuidError = null
                                            statusText = "Requested adding ${suggestion.name} to Ban list."
                                        } else {
                                            statusText = ctx.getString(R.string.settings_parcel_admin_not_authorized)
                                        }
                                    },
                                    enabled = canManage,
                                    variant = ThemedButtonVariant.OUTLINED,
                                ) { Text(stringResource(R.string.settings_parcel_admin_ban_resident)) }
                            }
                        }
                        if (selectedResident != null) {
                            Text(
                                stringResource(
                                    R.string.settings_parcel_admin_selected_resident,
                                    selectedResident!!.name,
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.linkpointPoliteStatus(),
                            )
                        }
                        ThemedButton(
                            onClick = {
                                showUuidFallback = !showUuidFallback
                                addUuidError = null
                            },
                            variant = ThemedButtonVariant.TEXT,
                            modifier =
                            Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("parcel_resident_uuid_fallback"),
                        ) {
                            Text(
                                stringResource(
                                    if (showUuidFallback) {
                                        R.string.settings_parcel_admin_hide_advanced_uuid
                                    } else {
                                        R.string.settings_parcel_admin_advanced_enter_uuid
                                    },
                                ),
                            )
                        }
                        if (showUuidFallback) {
                            ThemedTextField(
                                value = addUuidText,
                                onValueChange = {
                                    if (canManage) {
                                        addUuidText = it
                                        addUuidError = null
                                        residentSearchError = null
                                    }
                                },
                                readOnly = !canManage,
                                label = { Text(stringResource(R.string.settings_parcel_admin_resident_uuid_advanced)) },
                                isError = addUuidError != null,
                                supportingText = addUuidError?.let { err -> { Text(err) } },
                                singleLine = true,
                                modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .worldTextInputFocus(host.worldInput)
                                    .linkpointFieldError(addUuidError)
                                    .testTag("parcel_resident_uuid_input"),
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ThemedButton(
                                onClick = {
                                    val fallbackQueryUuid = parseFallbackUuid(residentQuery)
                                    val validation =
                                        validateParcelAccessInput(
                                            selectedResident = selectedResident,
                                            showUuidFallback = showUuidFallback,
                                            uuidText =
                                            if (addUuidText.isNotBlank()) {
                                                addUuidText
                                            } else {
                                                fallbackQueryUuid
                                                    ?.toString()
                                                    .orEmpty()
                                            },
                                        )
                                    residentSearchError = validation.searchError
                                    addUuidError = validation.uuidError
                                    val uid = validation.agentId
                                    if (uid != null) {
                                        if (host.session.updateParcelAccessList(
                                                false,
                                                (
                                                    allowedList +
                                                        ParcelAccessEntry(uid, name = selectedResident?.name.orEmpty())
                                                    ).distinctBy { it.agentId },
                                            )
                                        ) {
                                            addUuidText = ""
                                            selectedResident = null
                                            statusText = "Requested adding resident to Allowed list."
                                        } else {
                                            statusText = ctx.getString(R.string.settings_parcel_admin_not_authorized)
                                        }
                                    }
                                },
                                enabled = canManage,
                                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) { Text(stringResource(R.string.settings_parcel_admin_add_allowed)) }
                            ThemedButton(
                                onClick = {
                                    val fallbackQueryUuid = parseFallbackUuid(residentQuery)
                                    val validation =
                                        validateParcelAccessInput(
                                            selectedResident = selectedResident,
                                            showUuidFallback = showUuidFallback,
                                            uuidText =
                                            if (addUuidText.isNotBlank()) {
                                                addUuidText
                                            } else {
                                                fallbackQueryUuid
                                                    ?.toString()
                                                    .orEmpty()
                                            },
                                        )
                                    residentSearchError = validation.searchError
                                    addUuidError = validation.uuidError
                                    val uid = validation.agentId
                                    if (uid != null) {
                                        if (host.session.updateParcelAccessList(
                                                true,
                                                (
                                                    bannedList +
                                                        ParcelAccessEntry(uid, name = selectedResident?.name.orEmpty())
                                                    ).distinctBy { it.agentId },
                                            )
                                        ) {
                                            addUuidText = ""
                                            selectedResident = null
                                            statusText = "Requested adding resident to Ban list."
                                        } else {
                                            statusText = ctx.getString(R.string.settings_parcel_admin_not_authorized)
                                        }
                                    }
                                },
                                enabled = canManage,
                                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) { Text(stringResource(R.string.settings_parcel_admin_ban_resident)) }
                        }

                        Text(
                            stringResource(R.string.settings_parcel_admin_allowed, allowedList.size),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        for (entry in allowedList) {
                            val entryLabel = resolveResidentDisplayName(entry.name, knownNames[entry.agentId])
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(entryLabel, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                ThemedEntityIconButton(
                                    actionLabel = "Remove allowed",
                                    entityName = entryLabel,
                                    icon = Icons.Filled.Delete,
                                    enabled = canManage,
                                    onClick = {
                                        host.session.updateParcelAccessList(
                                            false,
                                            allowedList.filterNot {
                                                it.agentId ==
                                                    entry.agentId
                                            },
                                        )
                                    },
                                )
                            }
                        }

                        Text(
                            stringResource(R.string.settings_parcel_admin_banned, bannedList.size),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        for (entry in bannedList) {
                            val entryLabel = resolveResidentDisplayName(entry.name, knownNames[entry.agentId])
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(entryLabel, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                ThemedEntityIconButton(
                                    actionLabel = "Unban",
                                    entityName = entryLabel,
                                    icon = Icons.Filled.Delete,
                                    enabled = canManage,
                                    onClick = {
                                        host.session.updateParcelAccessList(
                                            true,
                                            bannedList.filterNot {
                                                it.agentId ==
                                                    entry.agentId
                                            },
                                        )
                                    },
                                )
                            }
                        }
                    }

                    ParcelAdminTab.TERRAFORM -> {
                        ThemedSectionTitle("Terraform Brush (Around Avatar)")
                        Text(
                            stringResource(R.string.settings_parcel_admin_applies_a_second_life_modifyland),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (act in TerraformAction.entries) {
                                ThemedChip(
                                    selected = terraformAction == act,
                                    onClick = { terraformAction = act },
                                    label = { Text(act.label) },
                                )
                            }
                        }
                        Text(
                            stringResource(
                                R.string.settings_parcel_admin_brush_size,
                                when (brushSize) {
                                    0 -> "Small"
                                    1 -> "Medium"
                                    else -> "Large"
                                },
                            ),
                            style = MaterialTheme.typography.labelMedium,
                        )
                        Row(
                            modifier = Modifier.selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(0 to "Small", 1 to "Medium", 2 to "Large").forEach { (sz, lbl) ->
                                ThemedChip(
                                    selected = brushSize == sz,
                                    onClick = { brushSize = sz },
                                    label = { Text(lbl) },
                                )
                            }
                        }
                        ThemedLabeledSlider(
                            label = "Brush Radius",
                            value = brushRadius,
                            onValueChange = { brushRadius = it },
                            valueRange = 2f..12f,
                            unit = SliderValueUnit.METERS,
                        )
                        ThemedButton(
                            onClick = {
                                host.session.terraformLand(
                                    terraformAction,
                                    brushSize = brushSize,
                                    radiusMeters = brushRadius,
                                )
                                statusText = "Applied ${terraformAction.label} brush around avatar."
                            },
                            enabled = canManage,
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(
                                    minHeight = 48.dp,
                                ).testTag("parcel_terraform_apply"),
                        ) {
                            Text(stringResource(R.string.settings_parcel_admin_apply_brush_here, terraformAction.label))
                        }
                    }

                    ParcelAdminTab.ESTATE -> {
                        EstateToolsSection(
                            host = host,
                            parcel = p,
                            onStatus = { statusText = it },
                        )
                    }
                }
            }
        }
    }

    val returnTypeToConfirm = pendingReturnType
    if (returnTypeToConfirm != null) {
        val isOthers = returnTypeToConfirm == 8L
        ConfirmDestructiveDialog(
            title =
            stringResource(
                if (isOthers) {
                    R.string.settings_parcel_admin_confirm_return_others_title
                } else {
                    R.string.settings_parcel_admin_confirm_return_group_title
                },
            ),
            message =
            stringResource(
                if (isOthers) {
                    R.string.settings_parcel_admin_confirm_return_others_message
                } else {
                    R.string.settings_parcel_admin_confirm_return_group_message
                },
            ),
            confirmLabel =
            stringResource(
                if (isOthers) {
                    R.string.settings_parcel_admin_return_others
                } else {
                    R.string.settings_parcel_admin_return_group
                },
            ),
            onConfirm = {
                pendingReturnType = null
                if (host.session.returnParcelObjects(returnTypeToConfirm)) {
                    statusText =
                        ctx.getString(
                            if (isOthers) {
                                R.string.settings_parcel_admin_return_others_requested
                            } else {
                                R.string.settings_parcel_admin_return_group_requested
                            },
                        )
                    scope.launch {
                        delay(500L)
                        val _ = runCatching { host.session.requestParcelObjectOwners() }
                    }
                } else {
                    statusText = ctx.getString(R.string.settings_parcel_admin_not_authorized)
                }
            },
            onDismiss = { pendingReturnType = null },
            confirmTestTag = if (isOthers) "parcel_confirm_return_others" else "parcel_confirm_return_group",
        )
    }

    val selectedIdsToReturn = pendingReturnSelectedIds
    if (!selectedIdsToReturn.isNullOrEmpty()) {
        ConfirmDestructiveDialog(
            title = stringResource(R.string.settings_parcel_admin_confirm_return_selected_title),
            message =
            stringResource(
                R.string.settings_parcel_admin_confirm_return_selected_message,
                selectedIdsToReturn.size,
            ),
            confirmLabel = stringResource(R.string.settings_parcel_admin_confirm_return_selected_action),
            onConfirm = {
                pendingReturnSelectedIds = null
                if (host.session.returnParcelObjects(16L, selectedIdsToReturn)) {
                    selectedOwnerIds = selectedOwnerIds - selectedIdsToReturn.toSet()
                    statusText = ctx.getString(R.string.settings_parcel_admin_return_selected_requested)
                    scope.launch {
                        delay(500L)
                        val _ = runCatching { host.session.requestParcelObjectOwners() }
                    }
                } else {
                    statusText = ctx.getString(R.string.settings_parcel_admin_not_authorized)
                }
            },
            onDismiss = { pendingReturnSelectedIds = null },
            confirmTestTag = "parcel_confirm_return_selected",
        )
    }
}

@Composable
private fun ParcelObjectsSection(
    parcel: ParcelInfo,
    host: ViewerHost,
    canManage: Boolean,
    saving: Boolean,
    autoReturnText: String,
    autoReturnError: String?,
    onAutoReturnTextChange: (String) -> Unit,
    onApplyAutoReturn: () -> Unit,
    objectOwners: List<ParcelObjectOwner>,
    knownNames: Map<UUID, String>,
    selectedOwnerIds: Set<UUID>,
    onToggleOwner: (UUID, Boolean) -> Unit,
    onRefreshOwners: () -> Unit,
    onRequestReturnSelected: () -> Unit,
    onRequestReturnOthers: () -> Unit,
    onRequestReturnGroup: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val primFraction = computePrimUsageFraction(parcel.totalPrims, parcel.maxPrims)

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant),
        modifier = Modifier.fillMaxWidth().testTag("parcel_objects_prim_summary"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text =
                    stringResource(
                        R.string.parcel_prim_usage_label,
                        parcel.totalPrims?.toString() ?: "—",
                        parcel.maxPrims?.toString() ?: "—",
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                )
                Text(
                    text = stringResource(R.string.parcel_area_sqm_label, parcel.areaSqm.toString()),
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant,
                )
            }
            ThemedLinearTrack(
                progress = primFraction,
                fillColor = if (primFraction >= 0.90f) cs.error else cs.primary,
                modifier = Modifier.fillMaxWidth().height(8.dp),
            )
        }
    }

    ThemedSectionTitle(stringResource(R.string.settings_parcel_admin_objects_section_title))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemedTextField(
            value = autoReturnText,
            onValueChange = onAutoReturnTextChange,
            readOnly = !canManage,
            label = { Text(stringResource(R.string.settings_parcel_admin_auto_return_label)) },
            isError = autoReturnError != null,
            supportingText = autoReturnError?.let { err -> { Text(err) } },
            singleLine = true,
            modifier =
            Modifier
                .weight(1f)
                .worldTextInputFocus(host.worldInput)
                .linkpointFieldError(autoReturnError)
                .testTag("parcel_auto_return_input"),
        )
        ThemedButton(
            onClick = onApplyAutoReturn,
            enabled = canManage && !saving,
            modifier =
            Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("parcel_auto_return_apply"),
        ) {
            Text(stringResource(R.string.settings_parcel_admin_auto_return_apply))
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemedSectionTitle(stringResource(R.string.settings_parcel_admin_object_owners_title))
        ThemedButton(
            onClick = onRefreshOwners,
            variant = ThemedButtonVariant.OUTLINED,
            modifier =
            Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("parcel_owners_refresh"),
        ) {
            Text(stringResource(R.string.settings_parcel_admin_refresh_owners))
        }
    }

    if (objectOwners.isEmpty()) {
        Text(
            text = stringResource(R.string.settings_parcel_admin_no_object_owners),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.linkpointPoliteStatus(),
        )
    } else {
        for (owner in objectOwners) {
            val ownerLabel =
                resolveResidentDisplayName(
                    owner.name,
                    if (!owner.isGroupOwned) knownNames[owner.ownerId] else null,
                )
            val summary =
                if (owner.isGroupOwned) {
                    stringResource(R.string.settings_parcel_admin_owner_group_prim_summary, owner.count)
                } else {
                    stringResource(R.string.settings_parcel_admin_owner_prim_summary, owner.count)
                }
            ThemedCheckboxRow(
                title = ownerLabel,
                summary = summary,
                checked = owner.ownerId in selectedOwnerIds,
                onCheckedChange = { checked -> onToggleOwner(owner.ownerId, checked) },
                enabled = canManage,
                modifier = Modifier.testTag("parcel_owner_row_${owner.ownerId}"),
            )
        }
    }

    ThemedButton(
        onClick = onRequestReturnSelected,
        enabled = canManage && selectedOwnerIds.isNotEmpty(),
        modifier =
        Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("parcel_return_selected"),
    ) {
        Text(stringResource(R.string.settings_parcel_admin_return_selected, selectedOwnerIds.size))
    }

    HorizontalDivider(color = cs.outlineVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ThemedButton(
            onClick = onRequestReturnOthers,
            enabled = canManage,
            modifier =
            Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("parcel_return_others"),
            variant = ThemedButtonVariant.OUTLINED,
        ) { Text(stringResource(R.string.settings_parcel_admin_return_others)) }
        ThemedButton(
            onClick = onRequestReturnGroup,
            enabled = canManage,
            modifier =
            Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("parcel_return_group"),
            variant = ThemedButtonVariant.OUTLINED,
        ) { Text(stringResource(R.string.settings_parcel_admin_return_group)) }
    }
}
