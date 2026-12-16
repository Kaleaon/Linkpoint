package app.linkpoint.viewer.ui

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.ParcelAccessEntry
import app.linkpoint.core.model.ParcelBoundaryOpResult
import app.linkpoint.core.model.ParcelFlags
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.model.ParcelLandingType
import app.linkpoint.core.model.ParcelObjectOwner
import app.linkpoint.core.model.ParcelOverlayFlags
import app.linkpoint.core.model.ParcelOverlayGrid
import app.linkpoint.core.model.ParcelSelectionBounds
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
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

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

private enum class ParcelLandToolMode {
    PARCEL_BOUNDS,
    TERRAFORM_BRUSH,
}

private enum class ParcelGridDragMode {
    SELECT,
    PAN,
}

private enum class ParcelBoundaryAction {
    SUBDIVIDE,
    JOIN,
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

internal data class ParcelPassValidation(
    val passPrice: Int = 0,
    val passHours: Float = 0f,
    val priceErrorRes: Int? = null,
    val hoursErrorRes: Int? = null,
) {
    val isValid: Boolean
        get() = priceErrorRes == null && hoursErrorRes == null
}

internal fun formatParcelPassHoursInput(passHours: Float): String {
    if (!passHours.isFinite() || passHours <= 0f) return "0"
    return if (passHours % 1f == 0f) {
        passHours.toInt().toString()
    } else {
        passHours.toString()
    }
}

internal fun validateParcelPassInput(
    sellPasses: Boolean,
    priceText: String,
    hoursText: String,
    fallbackPrice: Int = 0,
    fallbackHours: Float = 0f,
): ParcelPassValidation {
    val parsedPrice = priceText.trim().toIntOrNull()
    val parsedHours = hoursText.trim().toFloatOrNull()?.takeIf { it.isFinite() }
    if (!sellPasses) {
        val safePrice = parsedPrice?.takeIf { it >= 0 } ?: fallbackPrice.coerceAtLeast(0)
        val safeHours =
            parsedHours?.takeIf { it >= 0f }
                ?: fallbackHours.takeIf { it.isFinite() && it >= 0f }
                ?: 0f
        return ParcelPassValidation(
            passPrice = safePrice,
            passHours = safeHours,
        )
    }
    val validPrice = parsedPrice?.takeIf { it > 0 }
    val validHours = parsedHours?.takeIf { it > 0f }
    return ParcelPassValidation(
        passPrice = validPrice ?: 0,
        passHours = validHours ?: 0f,
        priceErrorRes = if (validPrice == null) R.string.settings_parcel_admin_pass_price_invalid else null,
        hoursErrorRes = if (validHours == null) R.string.settings_parcel_admin_pass_hours_invalid else null,
    )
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
    var passPriceText by remember(p?.localId, p?.passPrice) {
        mutableStateOf((p?.passPrice ?: 0).toString())
    }
    var passHoursText by remember(p?.localId, p?.passHours) {
        mutableStateOf(formatParcelPassHoursInput(p?.passHours ?: 0f))
    }
    var passPriceErrorRes by remember(p?.localId) { mutableStateOf<Int?>(null) }
    var passHoursErrorRes by remember(p?.localId) { mutableStateOf<Int?>(null) }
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

    var landToolMode by remember { mutableStateOf(ParcelLandToolMode.PARCEL_BOUNDS) }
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
        overridePassPrice: Int = p?.passPrice ?: 0,
        overridePassHours: Float = p?.passHours ?: 0f,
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
                passPrice = overridePassPrice,
                passHours = overridePassHours,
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
                        val cs = MaterialTheme.colorScheme
                        val sellPasses = (flags and ParcelFlags.USE_PASS_LIST) != 0L
                        val passPriceErrorText = passPriceErrorRes?.let { stringResource(it) }
                        val passHoursErrorText = passHoursErrorRes?.let { stringResource(it) }
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = cs.surfaceContainerLow,
                            border = BorderStroke(1.dp, cs.outlineVariant),
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag("parcel_pass_card"),
                        ) {
                            Column(
                                modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ThemedSectionTitle(stringResource(R.string.settings_parcel_admin_pass_title))
                                ThemedSwitchRow(
                                    title = stringResource(R.string.settings_parcel_admin_pass_sell_switch),
                                    summary = stringResource(R.string.settings_parcel_admin_pass_sell_summary),
                                    checked = sellPasses,
                                    onCheckedChange = { on ->
                                        if (canManage) {
                                            flags =
                                                if (on) {
                                                    flags or ParcelFlags.USE_PASS_LIST
                                                } else {
                                                    flags and ParcelFlags.USE_PASS_LIST.inv()
                                                }
                                            passPriceErrorRes = null
                                            passHoursErrorRes = null
                                        }
                                    },
                                    enabled = canManage,
                                    modifier = Modifier.testTag("parcel_pass_sell_switch"),
                                )
                                ThemedTextField(
                                    value = passPriceText,
                                    onValueChange = {
                                        if (canManage) {
                                            passPriceText = it
                                            passPriceErrorRes = null
                                        }
                                    },
                                    readOnly = !canManage,
                                    label = { Text(stringResource(R.string.settings_parcel_admin_pass_price_label)) },
                                    isError = passPriceErrorText != null,
                                    supportingText = passPriceErrorText?.let { err -> { Text(err) } },
                                    singleLine = true,
                                    modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .worldTextInputFocus(host.worldInput)
                                        .linkpointFieldError(passPriceErrorText)
                                        .testTag("parcel_pass_price_input"),
                                )
                                ThemedTextField(
                                    value = passHoursText,
                                    onValueChange = {
                                        if (canManage) {
                                            passHoursText = it
                                            passHoursErrorRes = null
                                        }
                                    },
                                    readOnly = !canManage,
                                    label = { Text(stringResource(R.string.settings_parcel_admin_pass_hours_label)) },
                                    isError = passHoursErrorText != null,
                                    supportingText = passHoursErrorText?.let { err -> { Text(err) } },
                                    singleLine = true,
                                    modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .worldTextInputFocus(host.worldInput)
                                        .linkpointFieldError(passHoursErrorText)
                                        .testTag("parcel_pass_hours_input"),
                                )
                                ThemedButton(
                                    onClick = {
                                        val validation =
                                            validateParcelPassInput(
                                                sellPasses = sellPasses,
                                                priceText = passPriceText,
                                                hoursText = passHoursText,
                                                fallbackPrice = p.passPrice,
                                                fallbackHours = p.passHours,
                                            )
                                        passPriceErrorRes = validation.priceErrorRes
                                        passHoursErrorRes = validation.hoursErrorRes
                                        if (validation.isValid) {
                                            saveParcelProperties(
                                                updateFlags = ParcelUpdateFlags.PASS,
                                                confirmedMessageRes = R.string.settings_parcel_admin_pass_confirmed,
                                                overridePassPrice = validation.passPrice,
                                                overridePassHours = validation.passHours,
                                            )
                                        }
                                    },
                                    enabled = canManage && !saving,
                                    modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("parcel_pass_apply"),
                                ) {
                                    Text(stringResource(R.string.settings_parcel_admin_pass_apply))
                                }
                            }
                        }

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
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ThemedChip(
                                selected = landToolMode == ParcelLandToolMode.PARCEL_BOUNDS,
                                onClick = { landToolMode = ParcelLandToolMode.PARCEL_BOUNDS },
                                label = { Text(stringResource(R.string.settings_parcel_bounds_mode_tab)) },
                                modifier = Modifier.testTag("parcel_land_mode_bounds"),
                            )
                            ThemedChip(
                                selected = landToolMode == ParcelLandToolMode.TERRAFORM_BRUSH,
                                onClick = { landToolMode = ParcelLandToolMode.TERRAFORM_BRUSH },
                                label = { Text(stringResource(R.string.settings_parcel_terraform_mode_tab)) },
                                modifier = Modifier.testTag("parcel_land_mode_terraform"),
                            )
                        }

                        if (landToolMode == ParcelLandToolMode.PARCEL_BOUNDS) {
                            ParcelBoundsSelectorSection(
                                host = host,
                                parcel = p,
                                onStatus = { statusText = it },
                            )
                        } else {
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

private const val PARCEL_GRID_MIN_ZOOM = 1f
private const val PARCEL_GRID_MAX_ZOOM = 4f
private const val PARCEL_GRID_ZOOM_STEP = 0.5f

internal fun parcelCanvasPointToRegionMeters(
    point: Offset,
    canvasWidth: Float,
    canvasHeight: Float,
    viewWest: Float,
    viewSouth: Float,
    visibleSpan: Float,
): Pair<Float, Float> {
    if (canvasWidth <= 0f || canvasHeight <= 0f) return 0f to 0f
    val rx = (viewWest + (point.x / canvasWidth) * visibleSpan)
        .coerceIn(0f, ParcelSelectionBounds.REGION_SIZE_METERS)
    val ry = (viewSouth + (1f - point.y / canvasHeight) * visibleSpan)
        .coerceIn(0f, ParcelSelectionBounds.REGION_SIZE_METERS)
    return rx to ry
}

@Composable
internal fun ParcelBoundsSelectorSection(
    host: ViewerHost,
    parcel: ParcelInfo,
    onStatus: (String) -> Unit,
    initialSelection: ParcelSelectionBounds? = null,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    val sessionState by host.session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val groups by host.session.groups.collectAsState()
    val estateCovenant by host.session.estateCovenant.collectAsState()
    val parcelOverlay by host.session.parcelOverlay.collectAsState()
    val terrainTile by host.terrainTileBitmap.collectAsState()
    val agentPosition by host.session.agentPosition.collectAsState()
    val canDivideOrJoin = remember(parcel, groups, estateCovenant, host.session.selfId) {
        host.session.canDivideOrJoinParcel(parcel)
    }

    var zoom by remember { mutableFloatStateOf(1f) }
    var centerX by remember { mutableFloatStateOf(128f) }
    var centerY by remember { mutableFloatStateOf(128f) }
    var dragMode by remember { mutableStateOf(ParcelGridDragMode.SELECT) }
    var selectedBounds by remember { mutableStateOf(initialSelection) }
    var pendingAction by remember { mutableStateOf<ParcelBoundaryAction?>(null) }
    var opInFlight by remember { mutableStateOf(false) }

    val visibleSpan = ParcelSelectionBounds.REGION_SIZE_METERS / zoom
    val halfSpan = visibleSpan * 0.5f
    val clampedCenterX = centerX.coerceIn(halfSpan, ParcelSelectionBounds.REGION_SIZE_METERS - halfSpan)
    val clampedCenterY = centerY.coerceIn(halfSpan, ParcelSelectionBounds.REGION_SIZE_METERS - halfSpan)
    val viewWest = clampedCenterX - halfSpan
    val viewSouth = clampedCenterY - halfSpan
    val viewNorth = clampedCenterY + halfSpan

    fun executeBoundaryAction(
        action: ParcelBoundaryAction,
        bounds: ParcelSelectionBounds,
    ) {
        val revBefore = host.session.parcelPropertiesRevision.value
        val result = when (action) {
            ParcelBoundaryAction.SUBDIVIDE ->
                host.session.divideParcel(bounds.west, bounds.south, bounds.east, bounds.north)

            ParcelBoundaryAction.JOIN ->
                host.session.joinParcel(bounds.west, bounds.south, bounds.east, bounds.north)
        }
        when (result) {
            ParcelBoundaryOpResult.Disconnected -> {
                onStatus(ctx.getString(R.string.shell_reconnecting_action_unavailable))
            }

            ParcelBoundaryOpResult.InvalidBounds -> {
                onStatus(ctx.getString(R.string.settings_parcel_bounds_invalid))
            }

            ParcelBoundaryOpResult.NotAuthorized -> {
                onStatus(ctx.getString(R.string.settings_parcel_bounds_unauthorized))
            }

            is ParcelBoundaryOpResult.Sent -> {
                opInFlight = true
                onStatus(
                    ctx.getString(
                        if (action == ParcelBoundaryAction.SUBDIVIDE) {
                            R.string.settings_parcel_bounds_subdividing
                        } else {
                            R.string.settings_parcel_bounds_joining
                        },
                    ),
                )
                scope.launch {
                    try {
                        val outcome = withTimeoutOrNull(5_000L) {
                            val revDeferred = async {
                                val _ = host.session.parcelPropertiesRevision.first { it > revBefore }
                                null as String?
                            }
                            val alertDeferred = async {
                                host.session.liveNotifications
                                    .first { it.kind == NotificationKind.SIMULATOR_ALERT && it.body.isNotBlank() }
                                    .body
                            }
                            try {
                                select<Pair<Boolean, String?>> {
                                    revDeferred.onAwait { true to null }
                                    alertDeferred.onAwait { alertBody -> false to alertBody }
                                }
                            } finally {
                                revDeferred.cancel()
                                alertDeferred.cancel()
                            }
                        }
                        when {
                            outcome == null -> {
                                onStatus(ctx.getString(R.string.settings_parcel_bounds_timeout))
                            }

                            !outcome.first && !outcome.second.isNullOrBlank() -> {
                                selectedBounds = null
                                onStatus(outcome.second!!)
                            }

                            else -> {
                                selectedBounds = null
                                onStatus(
                                    ctx.getString(
                                        if (action == ParcelBoundaryAction.SUBDIVIDE) {
                                            R.string.settings_parcel_bounds_subdivide_confirmed
                                        } else {
                                            R.string.settings_parcel_bounds_join_confirmed
                                        },
                                    ),
                                )
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } finally {
                        opInFlight = false
                    }
                }
            }
        }
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("parcel_bounds_selector_section"),
    ) {
        if (!isConnected) {
            SimulatorReconnectingBanner(testTag = "parcel_bounds_reconnecting_banner")
        }

        ThemedSectionTitle(stringResource(R.string.settings_parcel_bounds_title))
        Text(
            text = stringResource(R.string.settings_parcel_bounds_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
        )

        if (isConnected && !canDivideOrJoin) {
            Surface(
                color = cs.secondaryContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("parcel_bounds_unauthorized_notice"),
            ) {
                Text(
                    text = stringResource(R.string.settings_parcel_bounds_unauthorized),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSecondaryContainer,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }

        // Interaction mode & zoom/reset controls (all >= 48dp touch targets)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ThemedButton(
                onClick = { dragMode = ParcelGridDragMode.SELECT },
                variant = if (dragMode == ParcelGridDragMode.SELECT) {
                    ThemedButtonVariant.PRIMARY
                } else {
                    ThemedButtonVariant.OUTLINED
                },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("parcel_grid_mode_select"),
            ) {
                Text(stringResource(R.string.settings_parcel_bounds_select_mode))
            }
            ThemedButton(
                onClick = { dragMode = ParcelGridDragMode.PAN },
                variant = if (dragMode == ParcelGridDragMode.PAN) {
                    ThemedButtonVariant.PRIMARY
                } else {
                    ThemedButtonVariant.OUTLINED
                },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("parcel_grid_mode_pan"),
            ) {
                Text(stringResource(R.string.settings_parcel_bounds_pan_mode))
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ThemedButton(
                onClick = { zoom = (zoom - PARCEL_GRID_ZOOM_STEP).coerceAtLeast(PARCEL_GRID_MIN_ZOOM) },
                enabled = zoom > PARCEL_GRID_MIN_ZOOM,
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("parcel_grid_zoom_out"),
            ) {
                Icon(Icons.Filled.Remove, contentDescription = stringResource(R.string.settings_parcel_bounds_zoom_out))
            }
            Text(
                text = stringResource(
                    R.string.settings_parcel_bounds_zoom_level,
                    String.format(Locale.US, "%.1f", zoom),
                ),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .testTag("parcel_grid_zoom_label"),
            )
            ThemedButton(
                onClick = { zoom = (zoom + PARCEL_GRID_ZOOM_STEP).coerceAtMost(PARCEL_GRID_MAX_ZOOM) },
                enabled = zoom < PARCEL_GRID_MAX_ZOOM,
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("parcel_grid_zoom_in"),
            ) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.settings_parcel_bounds_zoom_in))
            }
            ThemedButton(
                onClick = {
                    zoom = 1f
                    centerX = 128f
                    centerY = 128f
                    selectedBounds = null
                    dragMode = ParcelGridDragMode.SELECT
                },
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("parcel_grid_reset"),
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.settings_parcel_bounds_reset), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        // 256m x 256m interactive 2D parcel grid canvas
        val selfColor = cs.primary.copy(alpha = 0.28f)
        val groupColor = cs.tertiary.copy(alpha = 0.28f)
        val otherColor = cs.secondary.copy(alpha = 0.24f)
        val forSaleColor = Color(0xFFFFC107).copy(alpha = 0.30f)
        val auctionColor = Color(0xFF9C27B0).copy(alpha = 0.30f)
        val borderColor = cs.onSurface.copy(alpha = 0.85f)
        val gridLineColor = cs.outlineVariant.copy(alpha = 0.35f)
        val selectionFill = cs.primary.copy(alpha = 0.35f)
        val selectionStroke = cs.primary
        val avatarColor = cs.error
        val avatarHalo = cs.surface

        Surface(
            shape = MaterialTheme.shapes.medium,
            color = cs.surfaceContainerHigh,
            border = BorderStroke(1.dp, cs.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(MaterialTheme.shapes.medium),
        ) {
            Box(Modifier.fillMaxSize()) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("parcel_grid_canvas")
                        .pointerInput(dragMode, zoom, clampedCenterX, clampedCenterY, isConnected) {
                            var anchorMeters: Pair<Float, Float>? = null
                            detectDragGestures(
                                onDragStart = { startOffset ->
                                    if (dragMode == ParcelGridDragMode.SELECT) {
                                        val start = parcelCanvasPointToRegionMeters(
                                            point = startOffset,
                                            canvasWidth = size.width.toFloat(),
                                            canvasHeight = size.height.toFloat(),
                                            viewWest = viewWest,
                                            viewSouth = viewSouth,
                                            visibleSpan = visibleSpan,
                                        )
                                        anchorMeters = start
                                        selectedBounds = ParcelSelectionBounds.fromDragPoints(
                                            start.first,
                                            start.second,
                                            start.first,
                                            start.second,
                                        )
                                    }
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    if (dragMode == ParcelGridDragMode.PAN) {
                                        if (size.width > 0 && size.height > 0) {
                                            val dxMeters = -(dragAmount.x / size.width.toFloat()) * visibleSpan
                                            val dyMeters = (dragAmount.y / size.height.toFloat()) * visibleSpan
                                            centerX = (centerX + dxMeters)
                                                .coerceIn(halfSpan, ParcelSelectionBounds.REGION_SIZE_METERS - halfSpan)
                                            centerY = (centerY + dyMeters)
                                                .coerceIn(halfSpan, ParcelSelectionBounds.REGION_SIZE_METERS - halfSpan)
                                        }
                                    } else {
                                        val anchor = anchorMeters ?: return@detectDragGestures
                                        val current = parcelCanvasPointToRegionMeters(
                                            point = change.position,
                                            canvasWidth = size.width.toFloat(),
                                            canvasHeight = size.height.toFloat(),
                                            viewWest = viewWest,
                                            viewSouth = viewSouth,
                                            visibleSpan = visibleSpan,
                                        )
                                        selectedBounds = ParcelSelectionBounds.fromDragPoints(
                                            anchor.first,
                                            anchor.second,
                                            current.first,
                                            current.second,
                                        )
                                    }
                                },
                                onDragEnd = {
                                    anchorMeters = null
                                    val finalBounds = selectedBounds
                                    if (dragMode == ParcelGridDragMode.SELECT && isConnected && finalBounds != null) {
                                        val _ = host.session.requestParcelProperties(
                                            west = finalBounds.west,
                                            south = finalBounds.south,
                                            east = finalBounds.east,
                                            north = finalBounds.north,
                                            snapSelection = false,
                                        )
                                    }
                                },
                                onDragCancel = {
                                    anchorMeters = null
                                },
                            )
                        },
                ) {
                    val canvasW = size.width
                    val canvasH = size.height
                    if (canvasW <= 0f || canvasH <= 0f) return@Canvas

                    // 1. Terrain tile background
                    val bmp = terrainTile
                    if (bmp != null && bmp.width > 0 && bmp.height > 0) {
                        val srcLeft = ((viewWest / ParcelSelectionBounds.REGION_SIZE_METERS) * bmp.width)
                            .roundToInt().coerceIn(0, bmp.width - 1)
                        val srcTop = (((ParcelSelectionBounds.REGION_SIZE_METERS - viewNorth) / ParcelSelectionBounds.REGION_SIZE_METERS) * bmp.height)
                            .roundToInt().coerceIn(0, bmp.height - 1)
                        val srcW = ((visibleSpan / ParcelSelectionBounds.REGION_SIZE_METERS) * bmp.width)
                            .roundToInt().coerceIn(1, bmp.width - srcLeft)
                        val srcH = ((visibleSpan / ParcelSelectionBounds.REGION_SIZE_METERS) * bmp.height)
                            .roundToInt().coerceIn(1, bmp.height - srcTop)
                        drawImage(
                            image = bmp,
                            srcOffset = IntOffset(srcLeft, srcTop),
                            srcSize = IntSize(srcW, srcH),
                            dstOffset = IntOffset.Zero,
                            dstSize = IntSize(canvasW.roundToInt().coerceAtLeast(1), canvasH.roundToInt().coerceAtLeast(1)),
                        )
                    }

                    fun regionXToPx(rx: Float): Float = ((rx - viewWest) / visibleSpan) * canvasW
                    fun regionYToPx(ry: Float): Float = (1f - (ry - viewSouth) / visibleSpan) * canvasH

                    // 2. Subtle 16m reference grid lines (or 4m lines when zoomed in >= 2x)
                    val gridStep = if (zoom >= 2f) 4f else 16f
                    var gx = 0f
                    while (gx <= ParcelSelectionBounds.REGION_SIZE_METERS) {
                        val xPx = regionXToPx(gx)
                        if (xPx in 0f..canvasW) {
                            drawLine(gridLineColor, Offset(xPx, 0f), Offset(xPx, canvasH), strokeWidth = 1f)
                        }
                        val yPx = regionYToPx(gx)
                        if (yPx in 0f..canvasH) {
                            drawLine(gridLineColor, Offset(0f, yPx), Offset(canvasW, yPx), strokeWidth = 1f)
                        }
                        gx += gridStep
                    }

                    // 3. Live 64x64 ParcelOverlay cells and borders
                    if (parcelOverlay.hasAnyData) {
                        val minCellX = (viewWest / ParcelSelectionBounds.GRID_STEP_METERS)
                            .toInt().coerceIn(0, ParcelOverlayGrid.GRID_SIZE - 1)
                        val maxCellX = ((viewWest + visibleSpan) / ParcelSelectionBounds.GRID_STEP_METERS)
                            .toInt().coerceIn(0, ParcelOverlayGrid.GRID_SIZE - 1)
                        val minCellY = (viewSouth / ParcelSelectionBounds.GRID_STEP_METERS)
                            .toInt().coerceIn(0, ParcelOverlayGrid.GRID_SIZE - 1)
                        val maxCellY = ((viewSouth + visibleSpan) / ParcelSelectionBounds.GRID_STEP_METERS)
                            .toInt().coerceIn(0, ParcelOverlayGrid.GRID_SIZE - 1)

                        for (cy in minCellY..maxCellY) {
                            val cellSouthY = cy * ParcelSelectionBounds.GRID_STEP_METERS
                            val cellNorthY = cellSouthY + ParcelSelectionBounds.GRID_STEP_METERS
                            val topPx = regionYToPx(cellNorthY)
                            val bottomPx = regionYToPx(cellSouthY)
                            val cellH = (bottomPx - topPx).coerceAtLeast(1f)
                            for (cx in minCellX..maxCellX) {
                                val cellWestX = cx * ParcelSelectionBounds.GRID_STEP_METERS
                                val cellEastX = cellWestX + ParcelSelectionBounds.GRID_STEP_METERS
                                val leftPx = regionXToPx(cellWestX)
                                val rightPx = regionXToPx(cellEastX)
                                val cellW = (rightPx - leftPx).coerceAtLeast(1f)

                                val tint = when (parcelOverlay.ownershipAt(cx, cy)) {
                                    ParcelOverlayFlags.OWNERSHIP_SELF -> selfColor
                                    ParcelOverlayFlags.OWNERSHIP_GROUP -> groupColor
                                    ParcelOverlayFlags.OWNERSHIP_OWNED -> otherColor
                                    ParcelOverlayFlags.OWNERSHIP_FOR_SALE -> forSaleColor
                                    ParcelOverlayFlags.OWNERSHIP_AUCTION -> auctionColor
                                    else -> null
                                }
                                if (tint != null) {
                                    drawRect(
                                        color = tint,
                                        topLeft = Offset(leftPx, topPx),
                                        size = Size(cellW, cellH),
                                    )
                                }
                                if (parcelOverlay.hasWestBorder(cx, cy)) {
                                    drawLine(
                                        color = borderColor,
                                        start = Offset(leftPx, topPx),
                                        end = Offset(leftPx, bottomPx),
                                        strokeWidth = 2f,
                                    )
                                }
                                if (parcelOverlay.hasSouthBorder(cx, cy)) {
                                    drawLine(
                                        color = borderColor,
                                        start = Offset(leftPx, bottomPx),
                                        end = Offset(rightPx, bottomPx),
                                        strokeWidth = 2f,
                                    )
                                }
                            }
                        }
                    }

                    // 4. Avatar position marker
                    val pos = agentPosition
                    if (pos != null) {
                        val avX = regionXToPx(pos.x.coerceIn(0f, ParcelSelectionBounds.REGION_SIZE_METERS))
                        val avY = regionYToPx(pos.y.coerceIn(0f, ParcelSelectionBounds.REGION_SIZE_METERS))
                        if (avX in -12f..(canvasW + 12f) && avY in -12f..(canvasH + 12f)) {
                            drawCircle(color = avatarHalo, radius = 7.dp.toPx(), center = Offset(avX, avY))
                            drawCircle(color = avatarColor, radius = 4.5.dp.toPx(), center = Offset(avX, avY))
                        }
                    }

                    // 5. Selected 4m-snapped rectangle
                    val sel = selectedBounds
                    if (sel != null) {
                        val left = regionXToPx(sel.west)
                        val right = regionXToPx(sel.east)
                        val top = regionYToPx(sel.north)
                        val bottom = regionYToPx(sel.south)
                        drawRect(
                            color = selectionFill,
                            topLeft = Offset(left, top),
                            size = Size((right - left).coerceAtLeast(2f), (bottom - top).coerceAtLeast(2f)),
                        )
                        drawRect(
                            color = selectionStroke,
                            topLeft = Offset(left, top),
                            size = Size((right - left).coerceAtLeast(2f), (bottom - top).coerceAtLeast(2f)),
                            style = Stroke(width = 2.5.dp.toPx()),
                        )
                    }
                }

                // North indicator badge
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(6.dp),
                    shape = MaterialTheme.shapes.extraSmall,
                    color = cs.inverseSurface.copy(alpha = 0.82f),
                ) {
                    Text(
                        text = stringResource(R.string.world_map_mini_north),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = cs.inverseOnSurface,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }

        // Compact legend row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ParcelLegendDot(color = cs.primary, label = stringResource(R.string.settings_parcel_bounds_legend_self))
            ParcelLegendDot(color = cs.tertiary, label = stringResource(R.string.settings_parcel_bounds_legend_group))
            ParcelLegendDot(color = cs.secondary, label = stringResource(R.string.settings_parcel_bounds_legend_other))
            ParcelLegendDot(color = cs.error, label = stringResource(R.string.settings_parcel_bounds_legend_avatar))
        }

        // Selected bounds and area readout
        Surface(
            shape = MaterialTheme.shapes.small,
            color = cs.surfaceContainerLow,
            border = BorderStroke(1.dp, cs.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("parcel_selection_summary"),
        ) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val sel = selectedBounds
                Text(
                    text = if (sel != null) {
                        stringResource(
                            R.string.settings_parcel_bounds_coords,
                            sel.west.toInt(),
                            sel.south.toInt(),
                            sel.east.toInt(),
                            sel.north.toInt(),
                        )
                    } else {
                        stringResource(R.string.settings_parcel_bounds_no_selection)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.testTag("parcel_selection_bounds_text"),
                )
                Text(
                    text = if (sel != null) {
                        stringResource(
                            R.string.settings_parcel_bounds_area,
                            BuyLandModalDefaults.formatWholeNumber(sel.areaSqm),
                        )
                    } else {
                        stringResource(R.string.settings_parcel_bounds_area_none)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.primary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("parcel_selection_area_text"),
                )
            }
        }

        // Subdivide & Join action buttons (all >= 48dp)
        val actionsEnabled = isConnected && canDivideOrJoin && selectedBounds != null && !opInFlight
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedButton(
                onClick = { pendingAction = ParcelBoundaryAction.SUBDIVIDE },
                enabled = actionsEnabled,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("parcel_subdivide_btn"),
            ) {
                Text(stringResource(R.string.settings_parcel_bounds_subdivide))
            }
            ThemedButton(
                onClick = { pendingAction = ParcelBoundaryAction.JOIN },
                enabled = actionsEnabled,
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("parcel_join_btn"),
            ) {
                Text(stringResource(R.string.settings_parcel_bounds_join))
            }
        }
    }

    val actionToConfirm = pendingAction
    val boundsToConfirm = selectedBounds
    if (actionToConfirm != null && boundsToConfirm != null) {
        val formattedArea = BuyLandModalDefaults.formatWholeNumber(boundsToConfirm.areaSqm)
        val isSubdivide = actionToConfirm == ParcelBoundaryAction.SUBDIVIDE
        ConfirmDestructiveDialog(
            title = stringResource(
                if (isSubdivide) {
                    R.string.settings_parcel_bounds_confirm_subdivide_title
                } else {
                    R.string.settings_parcel_bounds_confirm_join_title
                },
            ),
            message = stringResource(
                if (isSubdivide) {
                    R.string.settings_parcel_bounds_confirm_subdivide_message
                } else {
                    R.string.settings_parcel_bounds_confirm_join_message
                },
                formattedArea,
                boundsToConfirm.west.toInt(),
                boundsToConfirm.south.toInt(),
                boundsToConfirm.east.toInt(),
                boundsToConfirm.north.toInt(),
            ),
            confirmLabel = stringResource(
                if (isSubdivide) {
                    R.string.settings_parcel_bounds_subdivide
                } else {
                    R.string.settings_parcel_bounds_join
                },
            ),
            onConfirm = {
                pendingAction = null
                executeBoundaryAction(actionToConfirm, boundsToConfirm)
            },
            onDismiss = { pendingAction = null },
            confirmTestTag = if (isSubdivide) "parcel_confirm_subdivide" else "parcel_confirm_join",
        )
    }
}

@Composable
private fun ParcelLegendDot(
    color: Color,
    label: String,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
