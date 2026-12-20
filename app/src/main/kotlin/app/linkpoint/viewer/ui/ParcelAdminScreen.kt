package app.linkpoint.viewer.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandMore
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.DirPeopleResult
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.GridSearchState
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.LandResourcesReport
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.ParcelAccessEntry
import app.linkpoint.core.model.ParcelBoundaryOpResult
import app.linkpoint.core.model.ParcelCategory
import app.linkpoint.core.model.ParcelExperiencesState
import app.linkpoint.core.model.ParcelFlags
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.model.ParcelLandingType
import app.linkpoint.core.model.ParcelObjectOwner
import app.linkpoint.core.model.ParcelOverlayFlags
import app.linkpoint.core.model.ParcelOverlayGrid
import app.linkpoint.core.model.ParcelSelectionBounds
import app.linkpoint.core.model.ParcelUpdateFlags
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.model.TerraformAction
import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.MapTiles
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.audio.StreamStatus
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LinkpointAsyncStateDefaults
import app.linkpoint.viewer.ui.components.LinkpointInlineStatusBanner
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ResponsiveScreenContainer
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedCheckboxRow
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedEntityIconButton
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedLinearTrack
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointFieldError
import app.linkpoint.viewer.ui.components.linkpointFocusable
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import app.linkpoint.viewer.ui.crystal.CrystalLoader
import app.linkpoint.viewer.ui.crystal.CrystalLoaderVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

// Uses ResidentPicker.kt helpers (resolveResidentDisplayName falls back to "Loading resident...").

private enum class ParcelAdminTab(
    val label: String,
    @param:StringRes val labelRes: Int,
) {
    GENERAL("General", labelRes = R.string.enum_parcel_admin_tab_general),
    MEDIA("Media", labelRes = R.string.enum_parcel_admin_tab_media),
    PERMISSIONS("Options", labelRes = R.string.enum_parcel_admin_tab_permissions),
    OBJECTS("Objects", labelRes = R.string.enum_parcel_admin_tab_objects),
    ACCESS("Access & Return", labelRes = R.string.enum_parcel_admin_tab_access),
    TERRAFORM("Terraform", labelRes = R.string.enum_parcel_admin_tab_terraform),
    ESTATE("Land & Estate", labelRes = R.string.enum_parcel_admin_tab_estate),
    EXPERIENCES("Experiences", labelRes = R.string.enum_parcel_admin_tab_experiences),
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

private enum class ParcelSaveAction {
    GENERAL,
    MEDIA,
    LANDING,
    FLAGS,
    AUTO_RETURN,
    PASS,
    ACCESS_GROUP,
    ACCESS_GATES,
}

private enum class ParcelTexturePickerTarget {
    MEDIA_TEXTURE,
    PLACE_SNAPSHOT,
}

private val PARCEL_MEDIA_MIME_PRESETS = listOf(
    "",
    "video/mp4",
    "video/webm",
    "text/html",
    "image/png",
    "image/jpeg",
    "audio/mpeg",
    "audio/ogg",
)

internal data class ParcelAccessValidation(
    val agentId: UUID? = null,
    val searchError: UiText? = null,
    val uuidError: UiText? = null,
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
            uuidError = UiText.StringResource(R.string.settings_parcel_admin_error_invalid_uuid),
        )
    } else {
        ParcelAccessValidation(
            searchError = UiText.StringResource(R.string.settings_parcel_admin_error_select_resident),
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
private class ParcelAdminScreenState(
    val host: ViewerHost,
    val ctx: android.content.Context,
    val scope: kotlinx.coroutines.CoroutineScope,
    draftState: MutableState<ParcelEditDraft?>,
    residentQueryState: MutableState<String>,
    addUuidTextState: MutableState<String>,
) {
    var p: ParcelInfo? = null
    var canManage: Boolean = false

    var draft by draftState
    var autoReturnError by mutableStateOf<String?>(null)
    var passPriceErrorRes by mutableStateOf<Int?>(null)
    var passHoursErrorRes by mutableStateOf<Int?>(null)
    var selectedOwnerIds by mutableStateOf<Set<UUID>>(emptySet())
    var residentQuery by residentQueryState
    var addUuidText by addUuidTextState
    var showUuidFallback by mutableStateOf(false)
    var selectedResident by mutableStateOf<ResidentSuggestion?>(null)
    var residentSearchError by mutableStateOf<String?>(null)
    var addUuidError by mutableStateOf<String?>(null)
    var actionFeedback by mutableStateOf<AsyncActionFeedback>(AsyncActionFeedback.Idle)
    var retryAction by mutableStateOf<(() -> Unit)?>(null)
    var savingAction by mutableStateOf<ParcelSaveAction?>(null)
    val saving: Boolean
        get() = savingAction != null
    var pendingReturnType by mutableStateOf<Long?>(null)
    var pendingReturnSelectedIds by mutableStateOf<List<UUID>?>(null)
    var pendingBanTarget by mutableStateOf<PendingParcelBanTarget?>(null)
    var activeTexturePickerTarget by mutableStateOf<ParcelTexturePickerTarget?>(null)

    var landToolMode by mutableStateOf(ParcelLandToolMode.PARCEL_BOUNDS)
    var terraformAction by mutableStateOf(TerraformAction.FLATTEN)
    var brushSize by mutableIntStateOf(1)
    var brushRadius by mutableFloatStateOf(4f)

    fun awaitParcelConfirmation(
        action: ParcelSaveAction,
        revBefore: Long,
        confirmedMessageRes: Int,
        onConfirmed: () -> Unit,
        onRetry: () -> Unit,
    ) {
        savingAction = action
        retryAction = null
        actionFeedback = AsyncActionFeedback.Running(ctx.getString(R.string.settings_parcel_admin_saving_changes))
        scope.launch {
            try {
                val confirmed =
                    withTimeoutOrNull(5_000L) {
                        host.session.parcelPropertiesRevision.first { it > revBefore }
                    }
                if (confirmed != null) {
                    onConfirmed()
                    actionFeedback = AsyncActionFeedback.Success(ctx.getString(confirmedMessageRes))
                    retryAction = null
                } else {
                    actionFeedback = AsyncActionFeedback.Error(ctx.getString(R.string.settings_parcel_admin_save_timeout))
                    retryAction = onRetry
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                savingAction = null
            }
        }
    }

    fun saveParcelProperties(
        action: ParcelSaveAction,
        updateFlags: Long,
        confirmedMessageRes: Int,
        overrideLandingLocation: Vec3 = p?.userLocation ?: Vec3.ZERO,
        overrideLandingLookAt: Vec3 = p?.userLookAt ?: Vec3(1f, 0f, 0f),
        overrideLandingType: Int = p?.landingType ?: 0,
        overridePassPrice: Int = p?.passPrice ?: 0,
        overridePassHours: Float = p?.passHours ?: 0f,
    ) {
        val currentDraft = draft ?: p?.let(ParcelEditDraft::fromParcel) ?: return
        val retrySave: () -> Unit = {
            saveParcelProperties(
                action = action,
                updateFlags = updateFlags,
                confirmedMessageRes = confirmedMessageRes,
                overrideLandingLocation = overrideLandingLocation,
                overrideLandingLookAt = overrideLandingLookAt,
                overrideLandingType = overrideLandingType,
                overridePassPrice = overridePassPrice,
                overridePassHours = overridePassHours,
            )
        }
        if (host.session.state.value != ConnectionState.CONNECTED) {
            retryAction = retrySave
            actionFeedback = AsyncActionFeedback.Error(ctx.getString(R.string.shell_reconnecting_action_unavailable))
            return
        }
        val liveParcel = host.session.parcel.value
        if (liveParcel == null || liveParcel.localId != currentDraft.localId) {
            retryAction = null
            actionFeedback = AsyncActionFeedback.Error(
                if (liveParcel == null) {
                    ctx.getString(R.string.settings_parcel_admin_waiting_for_parcel_data_from)
                } else {
                    ctx.getString(
                        R.string.settings_parcel_admin_parcel_switched_notice,
                        liveParcel.name.ifBlank { "Parcel #${liveParcel.localId}" },
                    )
                },
            )
            return
        }
        if (!canManage || !host.session.canManageParcel(liveParcel)) {
            retryAction = null
            actionFeedback = AsyncActionFeedback.Error(ctx.getString(R.string.settings_parcel_admin_not_authorized))
            return
        }
        val revBefore = host.session.parcelPropertiesRevision.value
        val includeMusicUrl = (updateFlags and ParcelUpdateFlags.MUSIC_URL) != 0L
        val includeMediaUrl = (updateFlags and ParcelUpdateFlags.MEDIA_URL) != 0L
        val includeMediaId = (updateFlags and ParcelUpdateFlags.MEDIA_ID) != 0L
        val includeMediaAutoScale = (updateFlags and ParcelUpdateFlags.MEDIA_AUTO_SCALE) != 0L
        val includeExtendedMedia =
            action == ParcelSaveAction.MEDIA || includeMediaId || includeMediaAutoScale
        val includeCategory = (updateFlags and ParcelUpdateFlags.CATEGORY) != 0L
        val includeSnapshotId = (updateFlags and ParcelUpdateFlags.SNAPSHOT_ID) != 0L
        val sent =
            host.session.updateParcelProperties(
                name = currentDraft.name,
                description = currentDraft.description,
                musicUrl = if (includeMusicUrl) currentDraft.musicUrl else liveParcel.musicUrl,
                mediaUrl = if (includeMediaUrl) currentDraft.mediaUrl else liveParcel.mediaUrl,
                parcelFlags = currentDraft.flags,
                passPrice = overridePassPrice,
                passHours = overridePassHours,
                updateFlags = updateFlags,
                userLocation = overrideLandingLocation,
                userLookAt = overrideLandingLookAt,
                landingType = overrideLandingType,
                obscureMusic = if (includeExtendedMedia && includeMusicUrl) currentDraft.obscureMusic else liveParcel.obscureMusic,
                obscureMedia = if (includeExtendedMedia && includeMediaUrl) currentDraft.obscureMedia else liveParcel.obscureMedia,
                mediaId = if (includeMediaId) {
                    currentDraft.mediaTextureId ?: Messages.NULL_UUID
                } else {
                    liveParcel.media?.mediaId ?: Messages.NULL_UUID
                },
                mediaAutoScale = if (includeMediaAutoScale) {
                    currentDraft.mediaAutoScale
                } else {
                    liveParcel.media?.autoScale ?: true
                },
                mediaType = if (includeExtendedMedia) {
                    currentDraft.mediaType
                } else {
                    liveParcel.media?.type.orEmpty()
                },
                mediaDescription = if (includeExtendedMedia) {
                    currentDraft.mediaDescription
                } else {
                    liveParcel.media?.description.orEmpty()
                },
                mediaWidth = if (includeExtendedMedia) {
                    normalizeParcelMediaDimension(currentDraft.mediaWidthText)
                } else {
                    liveParcel.media?.width ?: 0
                },
                mediaHeight = if (includeExtendedMedia) {
                    normalizeParcelMediaDimension(currentDraft.mediaHeightText)
                } else {
                    liveParcel.media?.height ?: 0
                },
                mediaLoop = if (includeExtendedMedia) {
                    currentDraft.mediaLoop
                } else {
                    liveParcel.media?.loop ?: false
                },
                category = if (includeCategory) currentDraft.searchCategory.code else liveParcel.category,
                snapshotId = if (includeSnapshotId) {
                    currentDraft.snapshotId ?: Messages.NULL_UUID
                } else {
                    liveParcel.snapshotId ?: Messages.NULL_UUID
                },
            )
        if (!sent) {
            retryAction = null
            actionFeedback = AsyncActionFeedback.Error(ctx.getString(R.string.settings_parcel_admin_not_authorized))
            return
        }
        awaitParcelConfirmation(
            action = action,
            revBefore = revBefore,
            confirmedMessageRes = confirmedMessageRes,
            onConfirmed = {
                draft = (draft ?: currentDraft).clearDirtyForUpdateFlags(
                    updateFlags = updateFlags,
                    confirmedParcel = host.session.parcel.value,
                )
            },
            onRetry = retrySave,
        )
    }

    fun applyAutoReturnTimer() {
        val currentDraft = draft ?: p?.let(ParcelEditDraft::fromParcel) ?: return
        if (host.session.state.value != ConnectionState.CONNECTED) {
            retryAction = { applyAutoReturnTimer() }
            actionFeedback = AsyncActionFeedback.Error(ctx.getString(R.string.shell_reconnecting_action_unavailable))
            return
        }
        val liveParcel = host.session.parcel.value
        if (liveParcel == null || liveParcel.localId != currentDraft.localId) {
            retryAction = null
            actionFeedback = AsyncActionFeedback.Error(
                if (liveParcel == null) {
                    ctx.getString(R.string.settings_parcel_admin_waiting_for_parcel_data_from)
                } else {
                    ctx.getString(
                        R.string.settings_parcel_admin_parcel_switched_notice,
                        liveParcel.name.ifBlank { "Parcel #${liveParcel.localId}" },
                    )
                },
            )
            return
        }
        if (!canManage || !host.session.canManageParcel(liveParcel)) {
            retryAction = null
            actionFeedback = AsyncActionFeedback.Error(ctx.getString(R.string.settings_parcel_admin_not_authorized))
            return
        }
        val minutes = currentDraft.autoReturnText.trim().toIntOrNull()?.takeIf { it >= 0 }
        if (minutes == null) {
            autoReturnError = ctx.getString(R.string.settings_parcel_admin_auto_return_invalid)
            return
        }
        autoReturnError = null
        val revBefore = host.session.parcelPropertiesRevision.value
        if (!host.session.setParcelAutoReturn(minutes)) {
            retryAction = null
            actionFeedback = AsyncActionFeedback.Error(ctx.getString(R.string.settings_parcel_admin_not_authorized))
            return
        }
        awaitParcelConfirmation(
            action = ParcelSaveAction.AUTO_RETURN,
            revBefore = revBefore,
            confirmedMessageRes = R.string.settings_parcel_admin_auto_return_confirmed,
            onConfirmed = {
                draft = (draft ?: currentDraft).clearDirtyForAutoReturn(
                    confirmedParcel = host.session.parcel.value,
                )
            },
            onRetry = { applyAutoReturnTimer() },
        )
    }
}

@Composable
fun ParcelAdminScreen(host: ViewerHost) {
    LocalRecompositionObserver.current?.invoke("ParcelAdminScreen")
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val capabilities by host.session.capabilities.collectAsState()
    val hasLandResourcesCap = !capabilities["LandResources"].isNullOrBlank()
    val hasParcelPropertiesUpdateCap = !capabilities["ParcelPropertiesUpdate"].isNullOrBlank()
    val parcel by host.session.parcel.collectAsState()
    val sessionState by host.session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val region by host.session.region.collectAsState()
    val groups by host.session.groups.collectAsState()
    val estateCovenant by host.session.estateCovenant.collectAsState()
    val allowedList by host.session.parcelAllowedList.collectAsState()
    val bannedList by host.session.parcelBannedList.collectAsState()
    val parcelExperiences by host.session.parcelExperiences.collectAsState()
    val objectOwners by host.session.parcelObjectOwners.collectAsState()
    val audioState by host.parcelAudio.state.collectAsState()
    val audioSettings by host.audioSettings.collectAsState()
    val knownNames by host.session.knownNames.collectAsState()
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
        "experiences" -> ParcelAdminTab.EXPERIENCES
        else -> ParcelAdminTab.GENERAL
    }
    val p = parcel
    val canManage =
        remember(p, groups, estateCovenant, host.session.selfId) {
            p != null && host.session.canManageParcel(p)
        }

    val draftSaver = remember(host) { parcelEditDraftSaver { host.session.parcel.value } }
    val draftState = rememberSaveable(stateSaver = draftSaver) { mutableStateOf(p?.let(ParcelEditDraft::fromParcel)) }
    val residentQueryState = rememberSaveable { mutableStateOf("") }
    val addUuidTextState = rememberSaveable { mutableStateOf("") }
    val state = remember(host, ctx, scope, draftState, residentQueryState, addUuidTextState) {
        ParcelAdminScreenState(
            host = host,
            ctx = ctx,
            scope = scope,
            draftState = draftState,
            residentQueryState = residentQueryState,
            addUuidTextState = addUuidTextState,
        )
    }
    state.p = p
    state.canManage = canManage
    with(state) {
        LaunchedEffect(p) { if (p != null) draft = draft?.reconcile(p) ?: ParcelEditDraft.fromParcel(p) }
        val activeDraft = draft ?: p?.let(ParcelEditDraft::fromParcel)
        ParcelDirtyBackGuard(activeDraft?.hasDirtyFields == true, saving) {
            draft = activeDraft?.reloadServerValues() ?: p?.let(ParcelEditDraft::fromParcel)
        }
        val activeDraftLocalId = activeDraft?.localId
        val parcelLocalId = p?.localId
        LaunchedEffect(activeDraftLocalId) {
            autoReturnError = null
            passPriceErrorRes = null
            passHoursErrorRes = null
        }
        LaunchedEffect(parcelLocalId) {
            selectedOwnerIds = emptySet()
        }
        val landResourcesController = rememberParcelLandResourcesUiController(
            session = host.session,
            parcelKey = p?.localId,
            isConnected = isConnected,
            hasLandResourcesCap = hasLandResourcesCap,
        )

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

                    ParcelAdminTab.EXPERIENCES -> {
                        if (isConnected && parcelExperiences.capabilitiesAvailable) {
                            val _ = runCatching { host.session.requestParcelExperienceLists() }
                        }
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

        LaunchedEffect(activeTab, residentQuery, isConnected) {
            if (activeTab == ParcelAdminTab.ACCESS && isConnected) {
                val trimmed = residentQuery.trim()
                if (trimmed.length >= 2) {
                    delay(250)
                    // Local friend/nearby suggestions still render while disconnected;
                    // the directory search requires a live circuit and must not crash
                    // the screen if the connection drops during the debounce.
                    val _ = runCatching { host.session.searchPeople(trimmed) }
                }
            }
        }

        val maturityLabel = MapTiles.ratingName(region?.access).takeIf { it != "Unknown" }

        ResponsiveScreenContainer(
            modifier = Modifier.fillMaxSize(),
            maxWidth = 760.dp,
        ) {
            ThemedToolPanel(
                title = p?.name?.ifBlank { stringResource(R.string.settings_parcel_admin_title_fallback) }
                    ?: stringResource(R.string.settings_parcel_admin_land_and_parcel),
                subtitle =
                stringResource(
                    R.string.settings_parcel_admin_subtitle,
                    region?.name ?: "—",
                    p?.areaSqm ?: 0,
                    p?.totalPrims?.toString() ?: "—",
                    p?.maxPrims?.toString() ?: "—",
                ),
                headerActions = maturityLabel?.let { label ->
                    {
                        ParcelMaturityBadge(
                            label = label,
                            access = region?.access,
                        )
                    }
                },
                modifier = Modifier.fillMaxSize().testTag("parcel_admin_screen"),
            ) {
                if (p == null || activeDraft == null) {
                    if (!isConnected) {
                        SimulatorReconnectingBanner(testTag = "parcel_admin_reconnecting_banner")
                    }
                    LinkpointInlineStatusBanner(
                        feedback = actionFeedback,
                        onDismiss = if (actionFeedback !is AsyncActionFeedback.Running) {
                            {
                                actionFeedback = AsyncActionFeedback.Idle
                                retryAction = null
                            }
                        } else {
                            null
                        },
                        onRetry = retryAction,
                        testTag = "parcel_admin_status_banner",
                    )
                    LinkpointLoadingState(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("parcel_admin_loading_state"),
                        layout = LinkpointLoadingLayout.Block,
                        label = stringResource(R.string.settings_parcel_admin_waiting_for_parcel_data_from),
                        boundedAnimation = true,
                        action = {
                            ThemedButton(
                                onClick = {
                                    val bounds = parcelRetryBoundsForPosition(host.session.agentPosition.value)
                                    val sent = host.session.requestParcelProperties(
                                        west = bounds.west,
                                        south = bounds.south,
                                        east = bounds.east,
                                        north = bounds.north,
                                        snapSelection = false,
                                    )
                                    if (!sent) {
                                        retryAction = null
                                        actionFeedback = AsyncActionFeedback.Error(
                                            ctx.getString(R.string.shell_reconnecting_action_unavailable),
                                        )
                                    } else {
                                        actionFeedback = AsyncActionFeedback.Idle
                                        retryAction = null
                                    }
                                },
                                enabled = isConnected,
                                variant = ThemedButtonVariant.OUTLINED,
                                modifier = Modifier
                                    .defaultMinSize(
                                        minWidth = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                                        minHeight = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                                    )
                                    .testTag("parcel_admin_retry_btn"),
                            ) {
                                Text(stringResource(R.string.action_retry))
                            }
                        },
                    )
                    return@ThemedToolPanel
                }

                ThemedFlowActionRow(
                    horizontalSpacing = 8.dp,
                    verticalSpacing = 8.dp,
                    modifier = Modifier.testTag("parcel_hero_actions_row"),
                ) {
                    ThemedButton(
                        onClick = {
                            val target = p.userLocation.takeIf { it.x != 0f || it.y != 0f || it.z != 0f }
                                ?: host.session.agentPosition.value
                                ?: Vec3(128f, 128f, 30f)
                            val sent = host.session.teleportLocal(target.x, target.y, target.z)
                            retryAction = null
                            actionFeedback = if (sent) {
                                AsyncActionFeedback.Success(ctx.getString(R.string.parcel_action_teleport_started))
                            } else {
                                AsyncActionFeedback.Error(ctx.getString(R.string.parcel_action_teleport_unavailable))
                            }
                        },
                        enabled = isConnected,
                        variant = ThemedButtonVariant.PRIMARY,
                        modifier = Modifier
                            .defaultMinSize(
                                minWidth = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                                minHeight = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                            )
                            .testTag("parcel_action_teleport_here"),
                    ) {
                        Text(stringResource(R.string.parcel_action_teleport_here))
                    }
                    ThemedButton(
                        onClick = {
                            val createdId = runCatching { host.session.createLandmarkHere() }.getOrNull()
                            retryAction = null
                            actionFeedback = if (createdId != null) {
                                AsyncActionFeedback.Success(ctx.getString(R.string.parcel_action_landmark_saved))
                            } else {
                                AsyncActionFeedback.Error(ctx.getString(R.string.parcel_action_landmark_failed))
                            }
                        },
                        enabled = isConnected,
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .defaultMinSize(
                                minWidth = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                                minHeight = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                            )
                            .testTag("parcel_action_create_landmark"),
                    ) {
                        Text(stringResource(R.string.parcel_action_landmark))
                    }
                    ThemedButton(
                        onClick = {
                            host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "estate")
                        },
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .defaultMinSize(
                                minWidth = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                                minHeight = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                            )
                            .testTag("parcel_action_about_region"),
                    ) {
                        Text(stringResource(R.string.parcel_action_about_region))
                    }
                }

                if (!canManage) {
                    ThemedSurface(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        shape = MaterialTheme.shapes.small,
                        useDefaultBorder = false,
                        tonalElevation = 0.dp,
                        shadowElevation = 0.dp,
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

                val pendingSwitch = activeDraft.pendingParcelSwitch
                if (pendingSwitch != null) {
                    val cs = MaterialTheme.colorScheme
                    ThemedCard(
                        containerColor = cs.secondaryContainer,
                        contentColor = cs.onSecondaryContainer,
                        accentBarColor = cs.primary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("parcel_draft_switch_banner"),
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.settings_parcel_admin_parcel_switched_notice,
                                    pendingSwitch.name.ifBlank {
                                        stringResource(R.string.settings_parcel_admin_parcel_number, pendingSwitch.localId)
                                    },
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSecondaryContainer,
                                modifier = Modifier.linkpointPoliteStatus(),
                            )
                            ThemedFlowActionRow(horizontalSpacing = 8.dp) {
                                ThemedButton(
                                    onClick = {
                                        draft = activeDraft.discardAndLoadPendingParcel()
                                        autoReturnError = null
                                        passPriceErrorRes = null
                                        passHoursErrorRes = null
                                    },
                                    variant = ThemedButtonVariant.PRIMARY,
                                    modifier = Modifier
                                        .defaultMinSize(
                                            minWidth = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                                            minHeight = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                                        )
                                        .testTag("parcel_draft_discard_switch"),
                                ) {
                                    Text(stringResource(R.string.settings_parcel_admin_discard_and_load_new))
                                }
                                ThemedButton(
                                    onClick = { draft = activeDraft.keepEditingAfterParcelSwitch() },
                                    variant = ThemedButtonVariant.TEXT,
                                    modifier = Modifier
                                        .defaultMinSize(
                                            minWidth = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                                            minHeight = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                                        )
                                        .testTag("parcel_draft_keep_editing"),
                                ) {
                                    Text(stringResource(R.string.settings_parcel_admin_keep_editing))
                                }
                            }
                        }
                    }
                } else if (activeDraft.serverChangedWhileDirty) {
                    val cs = MaterialTheme.colorScheme
                    ThemedCard(
                        containerColor = cs.secondaryContainer,
                        contentColor = cs.onSecondaryContainer,
                        accentBarColor = cs.primary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("parcel_draft_conflict_banner"),
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.settings_parcel_admin_conflict_notice),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSecondaryContainer,
                                modifier = Modifier.linkpointPoliteStatus(),
                            )
                            ThemedFlowActionRow(horizontalSpacing = 8.dp) {
                                ThemedButton(
                                    onClick = { draft = activeDraft.keepLocalEdits() },
                                    variant = ThemedButtonVariant.PRIMARY,
                                    modifier = Modifier
                                        .defaultMinSize(
                                            minWidth = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                                            minHeight = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                                        )
                                        .testTag("parcel_draft_keep_local"),
                                ) {
                                    Text(stringResource(R.string.settings_parcel_admin_keep_local_edits))
                                }
                                ThemedButton(
                                    onClick = {
                                        draft = activeDraft.reloadServerValues()
                                        autoReturnError = null
                                        passPriceErrorRes = null
                                        passHoursErrorRes = null
                                    },
                                    variant = ThemedButtonVariant.TEXT,
                                    modifier = Modifier
                                        .defaultMinSize(
                                            minWidth = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                                            minHeight = LinkpointAsyncStateDefaults.MIN_ACTION_TOUCH_TARGET,
                                        )
                                        .testTag("parcel_draft_reload_server"),
                                ) {
                                    Text(stringResource(R.string.settings_parcel_admin_reload_server_values))
                                }
                            }
                        }
                    }
                }

                LinkpointInlineStatusBanner(
                    feedback = actionFeedback,
                    onDismiss = if (actionFeedback !is AsyncActionFeedback.Running) {
                        {
                            actionFeedback = AsyncActionFeedback.Idle
                            retryAction = null
                        }
                    } else {
                        null
                    },
                    onRetry = retryAction,
                    testTag = "parcel_admin_status_banner",
                )

                Column(
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when (activeTab) {
                        ParcelAdminTab.GENERAL -> {
                            GeneralTabContent(
                                p = p,
                                activeDraft = activeDraft,
                                canManage = canManage,
                                isConnected = isConnected,
                                knownNames = knownNames,
                                groups = groups,
                                landResourcesController = landResourcesController,
                            )
                        }

                        ParcelAdminTab.MEDIA -> {
                            MediaTabContent(
                                p = p,
                                activeDraft = activeDraft,
                                canManage = canManage,
                                hasParcelPropertiesUpdateCap = hasParcelPropertiesUpdateCap,
                                isConnected = isConnected,
                                audioState = audioState,
                                audioSettings = audioSettings,
                            )
                        }

                        ParcelAdminTab.PERMISSIONS -> {
                            PermissionsTabContent(
                                p = p,
                                activeDraft = activeDraft,
                                canManage = canManage,
                                isConnected = isConnected,
                            )
                        }

                        ParcelAdminTab.OBJECTS -> {
                            ObjectsTabContent(
                                p = p,
                                activeDraft = activeDraft,
                                canManage = canManage,
                                isConnected = isConnected,
                                objectOwners = objectOwners,
                                knownNames = knownNames,
                                landResourcesController = landResourcesController,
                            )
                        }

                        ParcelAdminTab.ACCESS -> {
                            AccessTabContent(
                                p = p,
                                activeDraft = activeDraft,
                                canManage = canManage,
                                isConnected = isConnected,
                                allowedList = allowedList,
                                bannedList = bannedList,
                                knownNames = knownNames,
                                friends = friends,
                                gridSearch = gridSearch,
                            )
                        }

                        ParcelAdminTab.TERRAFORM -> {
                            TerraformTabContent(
                                p = p,
                                region = region,
                                canManage = canManage,
                                isConnected = isConnected,
                            )
                        }

                        ParcelAdminTab.ESTATE -> {
                            EstateToolsSection(
                                host = host,
                                parcel = p,
                                onFeedback = { fb ->
                                    retryAction = null
                                    actionFeedback = fb
                                },
                            )
                        }

                        ParcelAdminTab.EXPERIENCES -> {
                            ParcelExperiencesTabContent(
                                parcelExperiences = parcelExperiences,
                                canManage = canManage,
                                isConnected = isConnected,
                            )
                        }
                    }
                }
            }
        }

        ConfirmationDialogs(p = p, bannedList = bannedList)

        activeTexturePickerTarget?.let { target ->
            val currentDraft = draft ?: p?.let(ParcelEditDraft::fromParcel)
            InventoryTexturePickerDialog(
                host = host,
                slot = ProfilePortraitSlot.SECOND_LIFE,
                titleOverride = stringResource(
                    if (target == ParcelTexturePickerTarget.MEDIA_TEXTURE) {
                        R.string.settings_parcel_admin_media_texture_picker_title
                    } else {
                        R.string.settings_parcel_admin_search_snapshot_picker_title
                    },
                ),
                onSelectTexture = { selectedUuid ->
                    if (canManage && currentDraft != null) {
                        draft = if (target == ParcelTexturePickerTarget.MEDIA_TEXTURE) {
                            currentDraft.withMediaTextureId(selectedUuid)
                        } else {
                            currentDraft.withSnapshotId(selectedUuid)
                        }
                    }
                    activeTexturePickerTarget = null
                },
                onDismiss = { activeTexturePickerTarget = null },
            )
        }
    }
}

@Composable
private fun ParcelAdminScreenState.ParcelExperiencesTabContent(
    parcelExperiences: ParcelExperiencesState,
    canManage: Boolean,
    isConnected: Boolean,
) {
    LandExperiencesPanel(
        scopeTag = "parcel",
        categories = listOf(
            LandExperienceListKind.ALLOWED,
            LandExperienceListKind.BLOCKED,
        ),
        listsByCategory = mapOf(
            LandExperienceListKind.ALLOWED to parcelExperiences.allowedIds,
            LandExperienceListKind.BLOCKED to parcelExperiences.blockedIds,
        ),
        summaries = parcelExperiences.summaries,
        isConnected = isConnected,
        capabilitiesAvailable = parcelExperiences.capabilitiesAvailable,
        findByNameAvailable = parcelExperiences.findByNameAvailable,
        canEdit = canManage,
        loading = parcelExperiences.loading,
        error = parcelExperiences.error,
        helperTextFor = { category ->
            when (category) {
                LandExperienceListKind.BLOCKED -> stringResource(
                    R.string.settings_land_experiences_parcel_helper_blocked,
                )

                else -> stringResource(
                    R.string.settings_land_experiences_parcel_helper_allowed,
                )
            }
        },
        onAddExperience = { category, expId ->
            val isBlocked = category == LandExperienceListKind.BLOCKED
            val base = if (isBlocked) parcelExperiences.blockedIds else parcelExperiences.allowedIds
            val updated = base.filterNot { it == expId } + expId
            val ok = runCatching {
                host.session.updateParcelExperienceList(blocked = isBlocked, experienceIds = updated)
            }.getOrElse { err ->
                return@LandExperiencesPanel Result.failure(err)
            }
            if (ok) {
                Result.success(Unit)
            } else {
                Result.failure(IllegalStateException(ctx.getString(R.string.settings_land_experiences_read_only_notice)))
            }
        },
        onRemoveExperience = { category, expId ->
            val isBlocked = category == LandExperienceListKind.BLOCKED
            val base = if (isBlocked) parcelExperiences.blockedIds else parcelExperiences.allowedIds
            val updated = base.filterNot { it == expId }
            val ok = runCatching {
                host.session.updateParcelExperienceList(blocked = isBlocked, experienceIds = updated)
            }.getOrElse { err ->
                return@LandExperiencesPanel Result.failure(err)
            }
            if (ok) {
                Result.success(Unit)
            } else {
                Result.failure(IllegalStateException(ctx.getString(R.string.settings_land_experiences_read_only_notice)))
            }
        },
        onRefresh = {
            val _ = runCatching { host.session.requestParcelExperienceLists() }
        },
        onSearchByName = { query ->
            host.session.findExperiencesByName(query)
        },
        worldInput = host.worldInput,
    )
}

@Composable
private fun ParcelAdminScreenState.GeneralTabContent(
    p: ParcelInfo,
    activeDraft: ParcelEditDraft,
    canManage: Boolean,
    isConnected: Boolean,
    knownNames: Map<UUID, String>,
    groups: List<GroupInfo>,
    landResourcesController: ParcelLandResourcesUiController,
) {
    // Visual prim usage meter card (aligned with Stitch Parcel cockpit mockup)
    val primFraction = computePrimUsageFraction(p.totalPrims, p.maxPrims)
    val remainingPrims = computeRemainingPrims(p.totalPrims, p.maxPrims)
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
                contentDescription = stringResource(R.string.parcel_prim_usage_meter_cd),
                modifier =
                Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .testTag("parcel_prim_usage_meter"),
            )
            Text(
                text = stringResource(
                    R.string.parcel_prim_remaining_label,
                    remainingPrims?.toString() ?: "—",
                ),
                style = MaterialTheme.typography.labelMedium,
                color = if (remainingPrims == 0) cs.error else cs.onSurfaceVariant,
                modifier = Modifier.testTag("parcel_prim_remaining"),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("parcel_prim_breakdown_grid"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ParcelPrimBreakdownTile(
                        label = stringResource(R.string.parcel_prim_breakdown_owner),
                        count = p.ownerPrims,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("parcel_prim_breakdown_owner"),
                    )
                    ParcelPrimBreakdownTile(
                        label = stringResource(R.string.parcel_prim_breakdown_group),
                        count = p.groupPrims,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("parcel_prim_breakdown_group"),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ParcelPrimBreakdownTile(
                        label = stringResource(R.string.parcel_prim_breakdown_others),
                        count = p.otherPrims,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("parcel_prim_breakdown_others"),
                    )
                    ParcelPrimBreakdownTile(
                        label = stringResource(R.string.parcel_prim_breakdown_temp),
                        count = p.tempPrims,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("parcel_prim_breakdown_temp"),
                    )
                }
            }
        }
    }

    ThemedButton(
        onClick = landResourcesController::toggleScriptInfo,
        variant = ThemedButtonVariant.OUTLINED,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("parcel_general_script_info_toggle"),
    ) {
        Text(
            stringResource(
                if (landResourcesController.showScriptInfo) {
                    R.string.settings_parcel_script_info_toggle_hide
                } else {
                    R.string.settings_parcel_script_info_toggle_show
                },
            ),
        )
    }
    if (landResourcesController.showScriptInfo) {
        ParcelScriptInfoSection(
            state = landResourcesController.state,
            onRefresh = landResourcesController.refresh,
        )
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
        value = activeDraft.name,
        onValueChange = { if (canManage) draft = activeDraft.withName(it) },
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
        value = activeDraft.description,
        onValueChange = { if (canManage) draft = activeDraft.withDescription(it) },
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
                action = ParcelSaveAction.GENERAL,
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
        if (savingAction == ParcelSaveAction.GENERAL) {
            CrystalLoader(
                modifier = Modifier.size(16.dp).testTag("parcel_save_general_progress"),
                variant = CrystalLoaderVariant.Inline,
                bounded = true,
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(stringResource(R.string.settings_parcel_admin_save_parcel_changes))
    }
}

@Composable
private fun ParcelAdminScreenState.MediaTabContent(
    p: ParcelInfo,
    activeDraft: ParcelEditDraft,
    canManage: Boolean,
    hasParcelPropertiesUpdateCap: Boolean,
    isConnected: Boolean,
    audioState: app.linkpoint.viewer.audio.ParcelAudioState,
    audioSettings: app.linkpoint.viewer.audio.AudioSettings,
) {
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
    val externalMediaUrl = validatedExternalParcelMediaUrl(activeDraft.mediaUrl)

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
                            if (activeDraft.musicUrl.isNotBlank() && activeDraft.musicUrl != p.musicUrl) {
                                host.parcelAudio.setCustomMusicUrl(activeDraft.musicUrl)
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
        value = activeDraft.musicUrl,
        onValueChange = { if (canManage) draft = activeDraft.withMusicUrl(it) },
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
        value = activeDraft.mediaUrl,
        onValueChange = { if (canManage) draft = activeDraft.withMediaUrl(it) },
        readOnly = !canManage,
        label = { Text(stringResource(R.string.settings_parcel_admin_parcel_media_url)) },
        singleLine = true,
        modifier =
        Modifier
            .fillMaxWidth()
            .worldTextInputFocus(host.worldInput)
            .testTag("parcel_media_url_input"),
    )
    ParcelMediaConfigCard(
        host = host,
        draft = activeDraft,
        canManage = canManage,
        hasParcelPropertiesUpdateCap = hasParcelPropertiesUpdateCap,
        onDraftChange = { draft = it },
        onChooseTexture = { activeTexturePickerTarget = ParcelTexturePickerTarget.MEDIA_TEXTURE },
    )
    ParcelAudioPrivacyCard(
        draft = activeDraft,
        canManage = canManage,
        hasParcelPropertiesUpdateCap = hasParcelPropertiesUpdateCap,
        onDraftChange = { draft = it },
    )
    ThemedButton(
        onClick = {
            val safeUrl = validatedExternalParcelMediaUrl(activeDraft.mediaUrl)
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
                action = ParcelSaveAction.MEDIA,
                updateFlags =
                ParcelUpdateFlags.MUSIC_URL or
                    ParcelUpdateFlags.MEDIA_URL or
                    ParcelUpdateFlags.MEDIA_ID or
                    ParcelUpdateFlags.MEDIA_AUTO_SCALE or
                    ParcelUpdateFlags.PARCEL_FLAGS,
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
        if (savingAction == ParcelSaveAction.MEDIA) {
            CrystalLoader(
                modifier = Modifier.size(16.dp).testTag("parcel_save_media_progress"),
                variant = CrystalLoaderVariant.Inline,
                bounded = true,
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(stringResource(R.string.settings_parcel_admin_save_parcel_changes))
    }
}

@Composable
private fun ParcelAdminScreenState.PermissionsTabContent(
    p: ParcelInfo,
    activeDraft: ParcelEditDraft,
    canManage: Boolean,
    isConnected: Boolean,
) {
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
            ThemedFlowActionRow(
                modifier = Modifier.selectableGroup(),
                horizontalSpacing = 6.dp,
            ) {
                ThemedChip(
                    selected = activeDraft.landingType == ParcelLandingType.NONE,
                    enabled = canManage,
                    onClick = { if (canManage) draft = activeDraft.withLandingType(ParcelLandingType.NONE) },
                    label = {
                        Text(stringResource(R.string.settings_parcel_admin_landing_blocked))
                    },
                    modifier = Modifier.testTag("parcel_landing_blocked"),
                )
                ThemedChip(
                    selected = activeDraft.landingType == ParcelLandingType.LANDING_POINT,
                    enabled = canManage,
                    onClick = {
                        if (canManage) draft = activeDraft.withLandingType(ParcelLandingType.LANDING_POINT)
                    },
                    label = {
                        Text(stringResource(R.string.settings_parcel_admin_landing_point))
                    },
                    modifier = Modifier.testTag("parcel_landing_point"),
                )
                ThemedChip(
                    selected = activeDraft.landingType == ParcelLandingType.DIRECT,
                    enabled = canManage,
                    onClick = { if (canManage) draft = activeDraft.withLandingType(ParcelLandingType.DIRECT) },
                    label = {
                        Text(stringResource(R.string.settings_parcel_admin_landing_anywhere))
                    },
                    modifier = Modifier.testTag("parcel_landing_anywhere"),
                )
            }
            val hasLandingPoint =
                activeDraft.landingLocation.x != 0f ||
                    activeDraft.landingLocation.y != 0f ||
                    activeDraft.landingLocation.z != 0f
            Text(
                text =
                if (hasLandingPoint) {
                    stringResource(
                        R.string.settings_parcel_admin_landing_coords,
                        LocaleFormatters.formatDecimal(activeDraft.landingLocation.x, decimals = 1),
                        LocaleFormatters.formatDecimal(activeDraft.landingLocation.y, decimals = 1),
                        LocaleFormatters.formatDecimal(activeDraft.landingLocation.z, decimals = 1),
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
                        val pos = host.session.agentPosition.value
                        if (pos == null) {
                            retryAction = null
                            actionFeedback =
                                AsyncActionFeedback.Error(
                                    ctx.getString(
                                        R.string.settings_parcel_admin_landing_position_unavailable,
                                    ),
                                )
                        } else {
                            var nextDraft =
                                activeDraft
                                    .withLandingLocation(pos)
                                    .withLandingLookAt(host.session.currentAvatarLookAt())
                            if (nextDraft.landingType == ParcelLandingType.NONE) {
                                nextDraft = nextDraft.withLandingType(ParcelLandingType.LANDING_POINT)
                            }
                            draft = nextDraft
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
                        draft =
                            activeDraft
                                .withLandingLocation(Vec3.ZERO)
                                .withLandingLookAt(Vec3(1f, 0f, 0f))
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
                        action = ParcelSaveAction.LANDING,
                        updateFlags = ParcelUpdateFlags.LANDING,
                        confirmedMessageRes = R.string.settings_parcel_admin_landing_confirmed,
                        overrideLandingLocation = activeDraft.landingLocation,
                        overrideLandingLookAt = activeDraft.landingLookAt,
                        overrideLandingType = activeDraft.landingType.code,
                    )
                },
                enabled = canManage && !saving,
                modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("parcel_landing_apply"),
            ) {
                if (savingAction == ParcelSaveAction.LANDING) {
                    CrystalLoader(
                        modifier = Modifier.size(16.dp).testTag("parcel_landing_apply_progress"),
                        variant = CrystalLoaderVariant.Inline,
                        bounded = true,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringResource(R.string.settings_parcel_admin_landing_apply))
            }
        }
    }

    ParcelSearchListingCard(
        host = host,
        draft = activeDraft,
        canManage = canManage,
        onDraftChange = { draft = it },
        onChooseSnapshot = { activeTexturePickerTarget = ParcelTexturePickerTarget.PLACE_SNAPSHOT },
    )

    ThemedSectionTitle(stringResource(R.string.world_parcel_section_rights_flags))
    val flagDefs =
        listOf(
            ParcelFlags.ALLOW_FLY to "Allow Flying",
            ParcelFlags.ALLOW_TERRAFORM to "Allow Edit Terrain",
            ParcelFlags.CREATE_OBJECTS to "Allow Anyone to Build",
            ParcelFlags.CREATE_GROUP_OBJECTS to "Allow Group to Build",
            ParcelFlags.ALLOW_ALL_OBJECT_ENTRY to "Allow Object Entry",
            ParcelFlags.ALLOW_GROUP_OBJECT_ENTRY to "Allow Group Object Entry",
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
        val checked = (activeDraft.flags and bit) != 0L
        ThemedSwitchRow(
            title = label,
            checked = checked,
            onCheckedChange = { on ->
                if (canManage) {
                    val nextFlags = if (on) (activeDraft.flags or bit) else (activeDraft.flags and bit.inv())
                    draft = activeDraft.withFlags(nextFlags)
                }
            },
            enabled = canManage,
        )
    }
    ThemedButton(
        onClick = {
            saveParcelProperties(
                action = ParcelSaveAction.FLAGS,
                updateFlags =
                ParcelUpdateFlags.OPTIONS_FLAGS or
                    ParcelUpdateFlags.CATEGORY or
                    ParcelUpdateFlags.SNAPSHOT_ID,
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
        if (savingAction == ParcelSaveAction.FLAGS) {
            CrystalLoader(
                modifier = Modifier.size(16.dp).testTag("parcel_save_flags_progress"),
                variant = CrystalLoaderVariant.Inline,
                bounded = true,
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(stringResource(R.string.settings_parcel_admin_apply_permissions))
    }
}

@Composable
private fun ParcelAdminScreenState.ObjectsTabContent(
    p: ParcelInfo,
    activeDraft: ParcelEditDraft,
    canManage: Boolean,
    isConnected: Boolean,
    objectOwners: List<ParcelObjectOwner>,
    knownNames: Map<UUID, String>,
    landResourcesController: ParcelLandResourcesUiController,
) {
    ParcelObjectsSection(
        parcel = p,
        host = host,
        canManage = canManage,
        saving = saving,
        savingAutoReturn = savingAction == ParcelSaveAction.AUTO_RETURN,
        autoReturnText = activeDraft.autoReturnText,
        autoReturnError = autoReturnError,
        onAutoReturnTextChange = {
            if (canManage) {
                draft = activeDraft.withAutoReturnText(it)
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
        showScriptInfo = landResourcesController.showScriptInfo,
        onToggleScriptInfo = landResourcesController::toggleScriptInfo,
        landResourcesState = landResourcesController.state,
        onRefreshScriptInfo = landResourcesController.refresh,
    )
}

@Composable
private fun ParcelAdminScreenState.AccessTabContent(
    p: ParcelInfo,
    activeDraft: ParcelEditDraft,
    canManage: Boolean,
    isConnected: Boolean,
    allowedList: List<ParcelAccessEntry>,
    bannedList: List<ParcelAccessEntry>,
    knownNames: Map<UUID, String>,
    friends: List<Friend>,
    gridSearch: GridSearchState,
) {
    val cs = MaterialTheme.colorScheme
    val hasAssignedGroup = p.groupId != null && p.groupId != Messages.NULL_UUID
    val groupAccessEnabled = (activeDraft.flags and ParcelFlags.USE_ACCESS_GROUP) != 0L
    val sellPasses = (activeDraft.flags and ParcelFlags.USE_PASS_LIST) != 0L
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
            ThemedSectionTitle(stringResource(R.string.settings_parcel_admin_access_pass_title))
            ThemedSwitchRow(
                title = stringResource(R.string.settings_parcel_admin_pass_sell_switch),
                summary = stringResource(R.string.settings_parcel_admin_pass_sell_summary),
                checked = sellPasses,
                onCheckedChange = { on ->
                    if (canManage) {
                        val nextFlags =
                            if (on) {
                                activeDraft.flags or ParcelFlags.USE_PASS_LIST
                            } else {
                                activeDraft.flags and ParcelFlags.USE_PASS_LIST.inv()
                            }
                        draft = activeDraft.withFlags(nextFlags)
                        passPriceErrorRes = null
                        passHoursErrorRes = null
                    }
                },
                enabled = canManage,
                modifier = Modifier.testTag("parcel_pass_sell_switch"),
            )
            ThemedTextField(
                value = activeDraft.passPriceText,
                onValueChange = {
                    if (canManage) {
                        draft = activeDraft.withPassPriceText(it)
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
                value = activeDraft.passHoursText,
                onValueChange = {
                    if (canManage) {
                        draft = activeDraft.withPassHoursText(it)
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
                            priceText = activeDraft.passPriceText,
                            hoursText = activeDraft.passHoursText,
                            fallbackPrice = p.passPrice,
                            fallbackHours = p.passHours,
                        )
                    passPriceErrorRes = validation.priceErrorRes
                    passHoursErrorRes = validation.hoursErrorRes
                    if (validation.isValid) {
                        saveParcelProperties(
                            action = ParcelSaveAction.PASS,
                            updateFlags = ParcelUpdateFlags.ACCESS,
                            confirmedMessageRes = R.string.settings_parcel_admin_access_pass_confirmed,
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
                if (savingAction == ParcelSaveAction.PASS) {
                    CrystalLoader(
                        modifier = Modifier.size(16.dp).testTag("parcel_pass_apply_progress"),
                        variant = CrystalLoaderVariant.Inline,
                        bounded = true,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringResource(R.string.settings_parcel_admin_access_pass_apply))
            }
        }
    }

    ParcelGroupAccessCard(
        draft = activeDraft,
        hasAssignedGroup = hasAssignedGroup,
        groupAccessEnabled = groupAccessEnabled,
        canManage = canManage,
        saving = saving,
        savingGroupAccess = savingAction == ParcelSaveAction.ACCESS_GROUP,
        onDraftChange = { draft = it },
        onApply = {
            saveParcelProperties(
                action = ParcelSaveAction.ACCESS_GROUP,
                updateFlags = ParcelUpdateFlags.ACCESS,
                confirmedMessageRes = R.string.settings_parcel_admin_access_pass_confirmed,
            )
        },
    )

    ParcelAccountVerificationGatesCard(
        draft = activeDraft,
        canManage = canManage,
        saving = saving,
        savingGates = savingAction == ParcelSaveAction.ACCESS_GATES,
        onDraftChange = { draft = it },
        onApply = {
            saveParcelProperties(
                action = ParcelSaveAction.ACCESS_GATES,
                updateFlags = ParcelUpdateFlags.ACCESS,
                confirmedMessageRes = R.string.settings_parcel_admin_access_pass_confirmed,
            )
        },
    )

    ThemedSectionTitle(stringResource(R.string.world_parcel_section_allowed_banned))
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
    ParcelAccessResidentSuggestions(
        host = host,
        residentQuery = residentQuery,
        directoryPeople = gridSearch.people,
        friends = friends,
        knownNames = knownNames,
        allowedList = allowedList,
        canManage = canManage,
        onSelectResident = { suggestion ->
            selectedResident = suggestion
            residentSearchError = null
            addUuidError = null
        },
        onRequestBan = { suggestion ->
            pendingBanTarget = PendingParcelBanTarget(
                agentId = suggestion.agentId,
                displayName = suggestion.name,
                entryName = suggestion.name,
                clearManualInputs = false,
            )
        },
        onAccessMutationResult = { succeeded, message ->
            if (succeeded) {
                selectedResident = null
                residentSearchError = null
                addUuidError = null
            }
            retryAction = null
            actionFeedback =
                if (succeeded) {
                    AsyncActionFeedback.Success(message)
                } else {
                    AsyncActionFeedback.Error(message)
                }
        },
    )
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
                residentSearchError = validation.searchError?.asString(ctx)
                addUuidError = validation.uuidError?.asString(ctx)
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
                        retryAction = null
                        actionFeedback =
                            AsyncActionFeedback.Success(
                                ctx.getString(R.string.settings_parcel_admin_added_allowed_feedback),
                            )
                    } else {
                        retryAction = null
                        actionFeedback =
                            AsyncActionFeedback.Error(
                                ctx.getString(R.string.settings_parcel_admin_not_authorized),
                            )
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
                residentSearchError = validation.searchError?.asString(ctx)
                addUuidError = validation.uuidError?.asString(ctx)
                val uid = validation.agentId
                if (uid != null) {
                    val displayName =
                        selectedResident?.name?.takeIf { it.isNotBlank() }
                            ?: knownNames[uid]?.takeIf { it.isNotBlank() }
                            ?: uid.toString()
                    pendingBanTarget = PendingParcelBanTarget(
                        agentId = uid,
                        displayName = displayName,
                        entryName = selectedResident?.name.orEmpty(),
                        clearManualInputs = true,
                    )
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
                actionLabel = stringResource(R.string.settings_parcel_admin_remove_allowed),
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
        val expiryLabel = formatParcelBanRemainingDuration(ctx, entry.time)
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(entryLabel, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            Text(
                text = expiryLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("parcel_ban_expiry_${entry.agentId}"),
            )
            ThemedEntityIconButton(
                actionLabel = stringResource(R.string.settings_parcel_admin_unban),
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

@Composable
private fun ParcelAdminScreenState.TerraformTabContent(
    p: ParcelInfo,
    region: RegionInfo?,
    canManage: Boolean,
    isConnected: Boolean,
) {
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
            onFeedback = { fb ->
                retryAction = null
                actionFeedback = fb
            },
        )
    } else {
        ThemedSectionTitle(stringResource(R.string.world_parcel_section_terraform_brush))
        Text(
            stringResource(R.string.settings_parcel_admin_applies_a_second_life_modifyland),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ThemedFlowActionRow(
            modifier = Modifier.selectableGroup(),
            horizontalSpacing = 6.dp,
        ) {
            for (act in TerraformAction.entries) {
                ThemedChip(
                    selected = terraformAction == act,
                    onClick = { terraformAction = act },
                    label = { Text(stringResource(act.labelRes())) },
                )
            }
        }
        Text(
            stringResource(
                R.string.settings_parcel_admin_brush_size,
                when (brushSize) {
                    0 -> stringResource(R.string.settings_parcel_admin_brush_small)
                    1 -> stringResource(R.string.world_build_studio_shininess_medium)
                    else -> stringResource(R.string.settings_parcel_admin_brush_large)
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
            label = stringResource(R.string.settings_parcel_admin_brush_radius),
            value = brushRadius,
            onValueChange = { brushRadius = it },
            valueRange = 2f..12f,
            unit = SliderValueUnit.METERS,
        )
        val terraformActionLabel = stringResource(terraformAction.labelRes())
        ThemedButton(
            onClick = {
                host.session.terraformLand(
                    terraformAction,
                    brushSize = brushSize,
                    radiusMeters = brushRadius,
                )
                retryAction = null
                actionFeedback =
                    AsyncActionFeedback.Success(
                        "Applied $terraformActionLabel brush around avatar.",
                    )
            },
            enabled = canManage,
            modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(
                    minHeight = 48.dp,
                ).testTag("parcel_terraform_apply"),
        ) {
            Text(stringResource(R.string.settings_parcel_admin_apply_brush_here, terraformActionLabel))
        }
    }
}

@Composable
private fun ParcelAdminScreenState.ConfirmationDialogs(
    p: ParcelInfo?,
    bannedList: List<ParcelAccessEntry>,
) {
    val banTargetToConfirm = pendingBanTarget
    if (banTargetToConfirm != null) {
        ParcelBanDurationDialog(
            residentName = banTargetToConfirm.displayName,
            onDismiss = { pendingBanTarget = null },
            onConfirm = { expiryEpochSeconds ->
                pendingBanTarget = null
                val updated = upsertParcelBanEntry(
                    existing = bannedList,
                    agentId = banTargetToConfirm.agentId,
                    expiryEpochSeconds = expiryEpochSeconds,
                    name = banTargetToConfirm.entryName,
                )
                if (host.session.updateParcelAccessList(true, updated)) {
                    if (banTargetToConfirm.clearManualInputs) {
                        addUuidText = ""
                        selectedResident = null
                    } else if (selectedResident?.agentId == banTargetToConfirm.agentId) {
                        selectedResident = null
                    }
                    residentSearchError = null
                    addUuidError = null
                    retryAction = null
                    actionFeedback =
                        AsyncActionFeedback.Success(
                            if (banTargetToConfirm.clearManualInputs) {
                                "Requested adding resident to Ban list."
                            } else {
                                "Requested adding ${banTargetToConfirm.displayName} to Ban list."
                            },
                        )
                } else {
                    retryAction = null
                    actionFeedback =
                        AsyncActionFeedback.Error(
                            ctx.getString(R.string.settings_parcel_admin_not_authorized),
                        )
                }
            },
        )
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
                    retryAction = null
                    actionFeedback =
                        AsyncActionFeedback.Success(
                            ctx.getString(
                                if (isOthers) {
                                    R.string.settings_parcel_admin_return_others_requested
                                } else {
                                    R.string.settings_parcel_admin_return_group_requested
                                },
                            ),
                        )
                    scope.launch {
                        delay(500L)
                        val _ = runCatching { host.session.requestParcelObjectOwners() }
                    }
                } else {
                    retryAction = null
                    actionFeedback =
                        AsyncActionFeedback.Error(ctx.getString(R.string.settings_parcel_admin_not_authorized))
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
                    retryAction = null
                    actionFeedback = AsyncActionFeedback.Success(ctx.getString(R.string.settings_parcel_admin_return_selected_requested))
                    scope.launch {
                        delay(500L)
                        val _ = runCatching { host.session.requestParcelObjectOwners() }
                    }
                } else {
                    retryAction = null
                    actionFeedback =
                        AsyncActionFeedback.Error(ctx.getString(R.string.settings_parcel_admin_not_authorized))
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
    savingAutoReturn: Boolean,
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
    showScriptInfo: Boolean,
    onToggleScriptInfo: () -> Unit,
    landResourcesState: ResourceLoadState<LandResourcesReport>,
    onRefreshScriptInfo: () -> Unit,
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
                contentDescription = stringResource(R.string.parcel_prim_usage_meter_cd),
                modifier = Modifier.fillMaxWidth().height(8.dp),
            )
        }
    }

    ThemedButton(
        onClick = onToggleScriptInfo,
        variant = ThemedButtonVariant.OUTLINED,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("parcel_objects_script_info_toggle"),
    ) {
        Text(
            stringResource(
                if (showScriptInfo) {
                    R.string.settings_parcel_script_info_toggle_hide
                } else {
                    R.string.settings_parcel_script_info_toggle_show
                },
            ),
        )
    }
    if (showScriptInfo) {
        ParcelScriptInfoSection(
            state = landResourcesState,
            onRefresh = onRefreshScriptInfo,
        )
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
            if (savingAutoReturn) {
                CrystalLoader(
                    modifier = Modifier.size(16.dp).testTag("parcel_auto_return_apply_progress"),
                    variant = CrystalLoaderVariant.Inline,
                    bounded = true,
                )
                Spacer(Modifier.width(8.dp))
            }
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

internal object ParcelGridAccessibility {
    const val KEYBOARD_PAN_STEP_METERS: Float = 16f
    const val KEYBOARD_SELECT_STEP_METERS: Float = ParcelSelectionBounds.GRID_STEP_METERS
    const val DEFAULT_KEYBOARD_SELECTION_SIZE_METERS: Float = 16f

    /**
     * Pan viewport center by ([deltaX], [deltaY]) meters on 4m grid boundaries, clamped within
     * the valid visible viewport bounds inside `0f..256f`.
     */
    fun panCenter(
        centerX: Float,
        centerY: Float,
        deltaX: Float,
        deltaY: Float,
        zoom: Float,
    ): Pair<Float, Float> {
        val clampedZoom = zoom.coerceIn(PARCEL_GRID_MIN_ZOOM, PARCEL_GRID_MAX_ZOOM)
        val visibleSpan = ParcelSelectionBounds.REGION_SIZE_METERS / clampedZoom
        val halfSpan = visibleSpan * 0.5f
        val step = ParcelSelectionBounds.GRID_STEP_METERS
        val minSnapped = ceil(halfSpan / step) * step
        val maxSnapped = floor((ParcelSelectionBounds.REGION_SIZE_METERS - halfSpan) / step) * step
        if (minSnapped > maxSnapped) {
            return (ParcelSelectionBounds.REGION_SIZE_METERS * 0.5f) to (ParcelSelectionBounds.REGION_SIZE_METERS * 0.5f)
        }
        val nextX = ParcelSelectionBounds.snapCoordinate(centerX + deltaX).coerceIn(minSnapped, maxSnapped)
        val nextY = ParcelSelectionBounds.snapCoordinate(centerY + deltaY).coerceIn(minSnapped, maxSnapped)
        return nextX to nextY
    }

    /** Create a 4m-snapped selection centered around ([centerX], [centerY]) clamped to `0f..256f`. */
    fun selectCenteredAt(
        centerX: Float,
        centerY: Float,
        sizeMeters: Float = DEFAULT_KEYBOARD_SELECTION_SIZE_METERS,
    ): ParcelSelectionBounds {
        val snappedSize = ParcelSelectionBounds.snapCoordinate(sizeMeters)
            .coerceAtLeast(ParcelSelectionBounds.GRID_STEP_METERS)
        val maxOrigin = (ParcelSelectionBounds.REGION_SIZE_METERS - snappedSize).coerceAtLeast(0f)
        val west = ParcelSelectionBounds.snapCoordinate(centerX - snappedSize * 0.5f).coerceIn(0f, maxOrigin)
        val south = ParcelSelectionBounds.snapCoordinate(centerY - snappedSize * 0.5f).coerceIn(0f, maxOrigin)
        return ParcelSelectionBounds(
            west = west,
            south = south,
            east = (west + snappedSize).coerceAtMost(ParcelSelectionBounds.REGION_SIZE_METERS),
            north = (south + snappedSize).coerceAtMost(ParcelSelectionBounds.REGION_SIZE_METERS),
        )
    }

    /**
     * Initialize a 4m-snapped selection at ([centerX], [centerY]) if [current] is null, or nudge
     * [current] by ([deltaX], [deltaY]) meters while keeping all edges 4m-snapped inside `0f..256f`.
     */
    fun nudgeOrInitSelection(
        current: ParcelSelectionBounds?,
        centerX: Float,
        centerY: Float,
        deltaX: Float,
        deltaY: Float,
    ): ParcelSelectionBounds {
        if (current == null) {
            return selectCenteredAt(centerX, centerY)
        }
        val width = ParcelSelectionBounds.snapCoordinate(current.widthMeters)
            .coerceAtLeast(ParcelSelectionBounds.GRID_STEP_METERS)
        val height = ParcelSelectionBounds.snapCoordinate(current.heightMeters)
            .coerceAtLeast(ParcelSelectionBounds.GRID_STEP_METERS)
        val maxWest = (ParcelSelectionBounds.REGION_SIZE_METERS - width).coerceAtLeast(0f)
        val maxSouth = (ParcelSelectionBounds.REGION_SIZE_METERS - height).coerceAtLeast(0f)
        val newWest = ParcelSelectionBounds.snapCoordinate(current.west + deltaX).coerceIn(0f, maxWest)
        val newSouth = ParcelSelectionBounds.snapCoordinate(current.south + deltaY).coerceIn(0f, maxSouth)
        return ParcelSelectionBounds(
            west = newWest,
            south = newSouth,
            east = (newWest + width).coerceAtMost(ParcelSelectionBounds.REGION_SIZE_METERS),
            north = (newSouth + height).coerceAtMost(ParcelSelectionBounds.REGION_SIZE_METERS),
        )
    }

    /** Build TalkBack semantics and custom accessibility actions for the parcel grid canvas. */
    fun buildParcelGridCanvasSemantics(
        canvasDescription: String,
        canvasState: String,
        panNorthLabel: String,
        panSouthLabel: String,
        panEastLabel: String,
        panWestLabel: String,
        zoomInLabel: String,
        zoomOutLabel: String,
        selectLabel: String,
        resetLabel: String,
        onPanNorth: () -> Unit,
        onPanSouth: () -> Unit,
        onPanEast: () -> Unit,
        onPanWest: () -> Unit,
        onZoomIn: () -> Unit,
        onZoomOut: () -> Unit,
        onSelect: () -> Unit,
        onReset: () -> Unit,
    ): SemanticsPropertyReceiver.() -> Unit = {
        contentDescription = canvasDescription
        stateDescription = canvasState
        customActions = listOf(
            CustomAccessibilityAction(panNorthLabel) {
                onPanNorth()
                true
            },
            CustomAccessibilityAction(panSouthLabel) {
                onPanSouth()
                true
            },
            CustomAccessibilityAction(panEastLabel) {
                onPanEast()
                true
            },
            CustomAccessibilityAction(panWestLabel) {
                onPanWest()
                true
            },
            CustomAccessibilityAction(zoomInLabel) {
                onZoomIn()
                true
            },
            CustomAccessibilityAction(zoomOutLabel) {
                onZoomOut()
                true
            },
            CustomAccessibilityAction(selectLabel) {
                onSelect()
                true
            },
            CustomAccessibilityAction(resetLabel) {
                onReset()
                true
            },
        )
    }

    /** Handle keyboard/D-pad events on the parcel grid canvas (ignores non-KeyDown events). */
    fun handleParcelGridKeyEvent(
        key: Key,
        type: KeyEventType,
        onMoveNorth: () -> Unit,
        onMoveSouth: () -> Unit,
        onMoveEast: () -> Unit,
        onMoveWest: () -> Unit,
        onZoomIn: () -> Unit,
        onZoomOut: () -> Unit,
        onConfirm: () -> Unit,
        onReset: () -> Unit,
    ): Boolean {
        if (type != KeyEventType.KeyDown) return false
        return when (key) {
            Key.DirectionUp -> {
                onMoveNorth()
                true
            }

            Key.DirectionDown -> {
                onMoveSouth()
                true
            }

            Key.DirectionRight -> {
                onMoveEast()
                true
            }

            Key.DirectionLeft -> {
                onMoveWest()
                true
            }

            Key.Plus, Key.Equals, Key.NumPadAdd, Key.ZoomIn -> {
                onZoomIn()
                true
            }

            Key.Minus, Key.NumPadSubtract, Key.ZoomOut -> {
                onZoomOut()
                true
            }

            Key.Enter, Key.NumPadEnter, Key.Spacebar, Key.DirectionCenter -> {
                onConfirm()
                true
            }

            Key.R, Key.Escape, Key.Zero, Key.NumPad0 -> {
                onReset()
                true
            }

            else -> false
        }
    }
}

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
    onFeedback: (AsyncActionFeedback) -> Unit,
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
    val canDivideOrJoin = remember(parcel, groups, estateCovenant, host.session.selfId) {
        host.session.canDivideOrJoinParcel(parcel)
    }

    var zoom by remember { mutableFloatStateOf(1f) }
    var centerX by remember { mutableFloatStateOf(128f) }
    var centerY by remember { mutableFloatStateOf(128f) }
    var dragMode by remember { mutableStateOf(ParcelGridDragMode.SELECT) }
    var selectedBounds by remember { mutableStateOf(initialSelection) }
    var pendingAction by remember { mutableStateOf<ParcelBoundaryAction?>(null) }
    var inFlightAction by remember { mutableStateOf<ParcelBoundaryAction?>(null) }
    val opInFlight = inFlightAction != null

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
                onFeedback(AsyncActionFeedback.Error(ctx.getString(R.string.shell_reconnecting_action_unavailable)))
            }

            ParcelBoundaryOpResult.InvalidBounds -> {
                onFeedback(AsyncActionFeedback.Error(ctx.getString(R.string.settings_parcel_bounds_invalid)))
            }

            ParcelBoundaryOpResult.NotAuthorized -> {
                onFeedback(AsyncActionFeedback.Error(ctx.getString(R.string.settings_parcel_bounds_unauthorized)))
            }

            is ParcelBoundaryOpResult.Sent -> {
                inFlightAction = action
                onFeedback(
                    AsyncActionFeedback.Running(
                        ctx.getString(
                            if (action == ParcelBoundaryAction.SUBDIVIDE) {
                                R.string.settings_parcel_bounds_subdividing
                            } else {
                                R.string.settings_parcel_bounds_joining
                            },
                        ),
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
                                onFeedback(AsyncActionFeedback.Error(ctx.getString(R.string.settings_parcel_bounds_timeout)))
                            }

                            !outcome.first && !outcome.second.isNullOrBlank() -> {
                                selectedBounds = null
                                onFeedback(AsyncActionFeedback.Error(outcome.second!!))
                            }

                            else -> {
                                selectedBounds = null
                                onFeedback(
                                    AsyncActionFeedback.Success(
                                        ctx.getString(
                                            if (action == ParcelBoundaryAction.SUBDIVIDE) {
                                                R.string.settings_parcel_bounds_subdivide_confirmed
                                            } else {
                                                R.string.settings_parcel_bounds_join_confirmed
                                            },
                                        ),
                                    ),
                                )
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } finally {
                        inFlightAction = null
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
            ThemedSurface(
                containerColor = cs.secondaryContainer,
                contentColor = cs.onSecondaryContainer,
                shape = MaterialTheme.shapes.small,
                useDefaultBorder = false,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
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
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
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
                selected = dragMode == ParcelGridDragMode.SELECT,
                semanticsRole = Role.RadioButton,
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
                selected = dragMode == ParcelGridDragMode.PAN,
                semanticsRole = Role.RadioButton,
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
                    LocaleFormatters.formatDecimal(zoom, decimals = 1),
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
        val lp = LocalLinkpoint.current
        val selfColor = cs.primary.copy(alpha = 0.28f)
        val groupColor = cs.tertiary.copy(alpha = 0.28f)
        val otherColor = cs.secondary.copy(alpha = 0.24f)
        val forSaleColor = lp.warn.copy(alpha = 0.30f)
        val auctionColor = lp.info.copy(alpha = 0.30f)
        val borderColor = cs.onSurface.copy(alpha = 0.85f)
        val gridLineColor = cs.outlineVariant.copy(alpha = 0.35f)
        val selectionFill = cs.primary.copy(alpha = 0.35f)
        val selectionStroke = cs.primary
        val avatarColor = cs.error
        val avatarHalo = cs.surface

        val zoomIn: () -> Unit = {
            zoom = (zoom + PARCEL_GRID_ZOOM_STEP).coerceAtMost(PARCEL_GRID_MAX_ZOOM)
        }
        val zoomOut: () -> Unit = {
            zoom = (zoom - PARCEL_GRID_ZOOM_STEP).coerceAtLeast(PARCEL_GRID_MIN_ZOOM)
        }
        val resetGrid: () -> Unit = {
            zoom = 1f
            centerX = 128f
            centerY = 128f
            selectedBounds = null
            dragMode = ParcelGridDragMode.SELECT
        }
        val panBy: (Float, Float) -> Unit = { dx, dy ->
            val (nextX, nextY) = ParcelGridAccessibility.panCenter(
                centerX = clampedCenterX,
                centerY = clampedCenterY,
                deltaX = dx,
                deltaY = dy,
                zoom = zoom,
            )
            centerX = nextX
            centerY = nextY
        }
        val moveGrid: (Float, Float) -> Unit = { dirX, dirY ->
            if (dragMode == ParcelGridDragMode.PAN) {
                panBy(
                    dirX * ParcelGridAccessibility.KEYBOARD_PAN_STEP_METERS,
                    dirY * ParcelGridAccessibility.KEYBOARD_PAN_STEP_METERS,
                )
            } else {
                selectedBounds = ParcelGridAccessibility.nudgeOrInitSelection(
                    current = selectedBounds,
                    centerX = clampedCenterX,
                    centerY = clampedCenterY,
                    deltaX = dirX * ParcelGridAccessibility.KEYBOARD_SELECT_STEP_METERS,
                    deltaY = dirY * ParcelGridAccessibility.KEYBOARD_SELECT_STEP_METERS,
                )
            }
        }
        val confirmOrSelectAtCenter: () -> Unit = {
            val targetBounds = selectedBounds ?: ParcelGridAccessibility.selectCenteredAt(
                centerX = clampedCenterX,
                centerY = clampedCenterY,
            ).also { selectedBounds = it }
            if (isConnected) {
                val _ = host.session.requestParcelProperties(
                    west = targetBounds.west,
                    south = targetBounds.south,
                    east = targetBounds.east,
                    north = targetBounds.north,
                    snapSelection = false,
                )
            }
        }

        val gridCanvasDescription = stringResource(R.string.settings_parcel_bounds_title)
        val modeLabel = stringResource(
            if (dragMode == ParcelGridDragMode.PAN) {
                R.string.settings_parcel_bounds_pan_mode
            } else {
                R.string.settings_parcel_bounds_select_mode
            },
        )
        val zoomText = stringResource(
            R.string.settings_parcel_bounds_zoom_level,
            LocaleFormatters.formatDecimal(zoom, decimals = 1),
        )
        val selectionStateText = selectedBounds?.let { sel ->
            stringResource(
                R.string.settings_parcel_bounds_coords,
                sel.west.toInt(),
                sel.south.toInt(),
                sel.east.toInt(),
                sel.north.toInt(),
            )
        } ?: stringResource(R.string.settings_parcel_bounds_no_selection)
        val gridCanvasState = "$modeLabel · $zoomText · $selectionStateText"
        val panNorthLabel = stringResource(R.string.world_map_action_pan_north)
        val panSouthLabel = stringResource(R.string.world_map_action_pan_south)
        val panEastLabel = stringResource(R.string.world_map_action_pan_east)
        val panWestLabel = stringResource(R.string.world_map_action_pan_west)
        val zoomInLabel = stringResource(R.string.settings_parcel_bounds_zoom_in)
        val zoomOutLabel = stringResource(R.string.settings_parcel_bounds_zoom_out)
        val selectActionLabel = stringResource(R.string.settings_parcel_bounds_select_mode)
        val resetActionLabel = stringResource(R.string.settings_parcel_bounds_reset)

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
                        .linkpointFocusable(shape = MaterialTheme.shapes.medium)
                        .onKeyEvent { event ->
                            ParcelGridAccessibility.handleParcelGridKeyEvent(
                                key = event.key,
                                type = event.type,
                                onMoveNorth = { moveGrid(0f, 1f) },
                                onMoveSouth = { moveGrid(0f, -1f) },
                                onMoveEast = { moveGrid(1f, 0f) },
                                onMoveWest = { moveGrid(-1f, 0f) },
                                onZoomIn = zoomIn,
                                onZoomOut = zoomOut,
                                onConfirm = confirmOrSelectAtCenter,
                                onReset = resetGrid,
                            )
                        }
                        .semantics(
                            properties = ParcelGridAccessibility.buildParcelGridCanvasSemantics(
                                canvasDescription = gridCanvasDescription,
                                canvasState = gridCanvasState,
                                panNorthLabel = panNorthLabel,
                                panSouthLabel = panSouthLabel,
                                panEastLabel = panEastLabel,
                                panWestLabel = panWestLabel,
                                zoomInLabel = zoomInLabel,
                                zoomOutLabel = zoomOutLabel,
                                selectLabel = selectActionLabel,
                                resetLabel = resetActionLabel,
                                onPanNorth = { panBy(0f, ParcelGridAccessibility.KEYBOARD_PAN_STEP_METERS) },
                                onPanSouth = { panBy(0f, -ParcelGridAccessibility.KEYBOARD_PAN_STEP_METERS) },
                                onPanEast = { panBy(ParcelGridAccessibility.KEYBOARD_PAN_STEP_METERS, 0f) },
                                onPanWest = { panBy(-ParcelGridAccessibility.KEYBOARD_PAN_STEP_METERS, 0f) },
                                onZoomIn = zoomIn,
                                onZoomOut = zoomOut,
                                onSelect = confirmOrSelectAtCenter,
                                onReset = resetGrid,
                            ),
                        )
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

                    // 4. Selected 4m-snapped rectangle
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

                // 5. Avatar position marker in a dedicated draw-phase overlay so movement does not recompose the grid
                ParcelBoundsAvatarMarkerOverlay(
                    agentPositionFlow = host.session.agentPosition,
                    viewWest = viewWest,
                    viewSouth = viewSouth,
                    visibleSpan = visibleSpan,
                    avatarHalo = avatarHalo,
                    avatarColor = avatarColor,
                    modifier = Modifier.fillMaxSize(),
                )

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
        ParcelBoundaryActionButtons(
            actionsEnabled = actionsEnabled,
            inFlightAction = inFlightAction,
            onSubdivide = { pendingAction = ParcelBoundaryAction.SUBDIVIDE },
            onJoin = { pendingAction = ParcelBoundaryAction.JOIN },
        )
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
private fun ParcelBoundaryActionButtons(
    actionsEnabled: Boolean,
    inFlightAction: ParcelBoundaryAction?,
    onSubdivide: () -> Unit,
    onJoin: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ThemedButton(
            onClick = onSubdivide,
            enabled = actionsEnabled,
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("parcel_subdivide_btn"),
        ) {
            if (inFlightAction == ParcelBoundaryAction.SUBDIVIDE) {
                CrystalLoader(
                    modifier = Modifier.size(16.dp).testTag("parcel_subdivide_progress"),
                    variant = CrystalLoaderVariant.Inline,
                    bounded = true,
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(stringResource(R.string.settings_parcel_bounds_subdivide))
        }
        ThemedButton(
            onClick = onJoin,
            enabled = actionsEnabled,
            variant = ThemedButtonVariant.OUTLINED,
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("parcel_join_btn"),
        ) {
            if (inFlightAction == ParcelBoundaryAction.JOIN) {
                CrystalLoader(
                    modifier = Modifier.size(16.dp).testTag("parcel_join_progress"),
                    variant = CrystalLoaderVariant.Inline,
                    bounded = true,
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(stringResource(R.string.settings_parcel_bounds_join))
        }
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

@Composable
private fun ParcelAccessResidentSuggestions(
    host: ViewerHost,
    residentQuery: String,
    directoryPeople: List<DirPeopleResult>,
    friends: List<Friend>,
    knownNames: Map<UUID, String>,
    allowedList: List<ParcelAccessEntry>,
    canManage: Boolean,
    onSelectResident: (ResidentSuggestion) -> Unit,
    onRequestBan: (ResidentSuggestion) -> Unit,
    onAccessMutationResult: (succeeded: Boolean, message: String) -> Unit,
) {
    val ctx = LocalContext.current
    val nearbyAvatars by host.session.nearby.collectAsState()
    val residentSourceLabels = residentSuggestionSourceLabels()
    val suggestions =
        remember(
            residentQuery,
            directoryPeople,
            nearbyAvatars,
            friends,
            knownNames,
            host.session.selfId,
            residentSourceLabels,
        ) {
            buildResidentSuggestions(
                query = residentQuery,
                directoryPeople = directoryPeople,
                nearbyAvatars = nearbyAvatars,
                friends = friends,
                knownNames = knownNames,
                selfId = host.session.selfId,
                sourceLabels = residentSourceLabels,
            ).take(8)
        }
    val suggestionDensityTokens = LocalLinkpointLook.current.densityTokens
    for (suggestion in suggestions) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .audioClickable(role = Role.Button) {
                        onSelectResident(suggestion)
                    }
                    .padding(vertical = suggestionDensityTokens.rowVerticalPadding)
                    .testTag("parcel_resident_suggestion_${suggestion.agentId}"),
                verticalArrangement = Arrangement.Center,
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
                        onAccessMutationResult(true, "Requested adding ${suggestion.name} to Allowed list.")
                    } else {
                        onAccessMutationResult(false, ctx.getString(R.string.settings_parcel_admin_not_authorized))
                    }
                },
                enabled = canManage,
                variant = ThemedButtonVariant.OUTLINED,
            ) { Text(stringResource(R.string.settings_parcel_admin_add_allowed)) }
            ThemedButton(
                onClick = { onRequestBan(suggestion) },
                enabled = canManage,
                variant = ThemedButtonVariant.OUTLINED,
            ) { Text(stringResource(R.string.settings_parcel_admin_ban_resident)) }
        }
    }
}

@Composable
private fun ParcelBoundsAvatarMarkerOverlay(
    agentPositionFlow: StateFlow<Vec3?>,
    viewWest: Float,
    viewSouth: Float,
    visibleSpan: Float,
    avatarHalo: Color,
    avatarColor: Color,
    modifier: Modifier = Modifier,
) {
    val agentPositionState = agentPositionFlow.collectAsState()
    Canvas(modifier = modifier) {
        val canvasW = size.width
        val canvasH = size.height
        if (canvasW <= 0f || canvasH <= 0f) return@Canvas
        val pos = agentPositionState.value ?: return@Canvas
        val avX = ((pos.x.coerceIn(0f, ParcelSelectionBounds.REGION_SIZE_METERS) - viewWest) / visibleSpan) * canvasW
        val avY = (1f - (pos.y.coerceIn(0f, ParcelSelectionBounds.REGION_SIZE_METERS) - viewSouth) / visibleSpan) * canvasH
        if (avX in -12f..(canvasW + 12f) && avY in -12f..(canvasH + 12f)) {
            drawCircle(color = avatarHalo, radius = 7.dp.toPx(), center = Offset(avX, avY))
            drawCircle(color = avatarColor, radius = 4.5.dp.toPx(), center = Offset(avX, avY))
        }
    }
}

@Composable
private fun ParcelDirtyBackGuard(
    hasDirtyFields: Boolean,
    saving: Boolean,
    onDiscard: () -> Unit,
) {
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    var showDiscardConfirm by remember { mutableStateOf(false) }
    var pendingBackAfterDiscard by remember { mutableStateOf(false) }

    BackHandler(enabled = hasDirtyFields && !saving) {
        showDiscardConfirm = true
    }

    LaunchedEffect(pendingBackAfterDiscard, hasDirtyFields) {
        if (pendingBackAfterDiscard && !hasDirtyFields) {
            pendingBackAfterDiscard = false
            backDispatcher?.onBackPressed()
        }
    }

    if (showDiscardConfirm && !saving) {
        app.linkpoint.viewer.ui.components.ConfirmDiscardChangesDialog(
            onDiscard = {
                showDiscardConfirm = false
                onDiscard()
                pendingBackAfterDiscard = true
            },
            onKeepEditing = { showDiscardConfirm = false },
            discardTestTag = "parcel_discard_confirm",
            keepEditingTestTag = "parcel_discard_keep_editing",
        )
    }
}

@Composable
private fun ParcelTextureSelectorRow(
    host: ViewerHost,
    label: String,
    textureId: UUID?,
    canManage: Boolean,
    chooseTag: String,
    clearTag: String,
    valueTag: String,
    onChoose: () -> Unit,
    onClear: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val inventory by host.session.inventory.collectAsState()
    val validTextureId = textureId?.takeUnless { it == Messages.NULL_UUID }
    val inventoryName = remember(inventory.items, validTextureId) {
        validTextureId?.let { id ->
            inventory.items.values
                .asSequence()
                .flatten()
                .firstOrNull { it.assetId == id }
                ?.name
                ?.takeIf { it.isNotBlank() }
        }
    }
    val displayTitle = inventoryName
        ?: validTextureId?.toString()?.take(8)?.plus("…")
        ?: stringResource(R.string.settings_parcel_admin_media_texture_none)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = cs.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ProfileTexturePreview(
                    host = host,
                    textureId = validTextureId,
                    contentDescription = label,
                    previewSize = 48.dp,
                    modifier = Modifier.size(48.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag(valueTag),
                    )
                    if (validTextureId != null) {
                        Text(
                            text = validTextureId.toString(),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ThemedButton(
                    onClick = onChoose,
                    enabled = canManage,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag(chooseTag),
                ) {
                    Text(stringResource(R.string.settings_parcel_admin_media_texture_choose))
                }
                ThemedButton(
                    onClick = onClear,
                    enabled = canManage && validTextureId != null,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag(clearTag),
                ) {
                    Text(stringResource(R.string.settings_parcel_admin_media_texture_clear))
                }
            }
        }
    }
}

@Composable
private fun ParcelMediaConfigCard(
    host: ViewerHost,
    draft: ParcelEditDraft,
    canManage: Boolean,
    hasParcelPropertiesUpdateCap: Boolean,
    onDraftChange: (ParcelEditDraft) -> Unit,
    onChooseTexture: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val capEditable = canManage && hasParcelPropertiesUpdateCap
    var mimeMenuExpanded by remember { mutableStateOf(false) }
    val mimeOptions = remember(draft.mediaType) {
        val trimmed = draft.mediaType.trim()
        if (trimmed.isNotEmpty() && trimmed !in PARCEL_MEDIA_MIME_PRESETS) {
            PARCEL_MEDIA_MIME_PRESETS + trimmed
        } else {
            PARCEL_MEDIA_MIME_PRESETS
        }
    }
    val mimeAutoLabel = stringResource(R.string.settings_parcel_admin_media_mime_none)
    val selectedMimeLabel = draft.mediaType.trim().ifBlank { mimeAutoLabel }

    ThemedSurface(
        shape = MaterialTheme.shapes.medium,
        containerColor = cs.surfaceContainerLow,
        modifier =
        Modifier
            .fillMaxWidth()
            .testTag("parcel_media_config_card"),
    ) {
        Column(
            modifier =
            Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ThemedSectionTitle(stringResource(R.string.settings_parcel_admin_media_config_title))
            if (!hasParcelPropertiesUpdateCap) {
                Text(
                    text = stringResource(R.string.settings_parcel_admin_media_cap_unsupported),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.testTag("parcel_media_cap_unsupported_note"),
                )
            }
            ParcelTextureSelectorRow(
                host = host,
                label = stringResource(R.string.settings_parcel_admin_media_replace_texture),
                textureId = draft.mediaTextureId,
                canManage = canManage,
                chooseTag = "parcel_media_texture_choose",
                clearTag = "parcel_media_texture_clear",
                valueTag = "parcel_media_texture_value",
                onChoose = onChooseTexture,
                onClear = {
                    if (canManage) {
                        onDraftChange(draft.withMediaTextureId(null))
                    }
                },
            )
            Box(modifier = Modifier.fillMaxWidth()) {
                ThemedSurface(
                    shape = MaterialTheme.shapes.small,
                    containerColor = cs.surfaceContainerLowest,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .audioClickable(
                            enabled = capEditable,
                            role = Role.DropdownList,
                            onClick = { mimeMenuExpanded = true },
                        )
                        .testTag("parcel_media_mime_dropdown"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_parcel_admin_media_mime_type),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                            Text(
                                text = selectedMimeLabel,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (capEditable) cs.onSurface else cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            imageVector = Icons.Filled.ExpandMore,
                            contentDescription = null,
                            tint = cs.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                ThemedDropdownMenu(
                    expanded = mimeMenuExpanded,
                    onDismissRequest = { mimeMenuExpanded = false },
                ) {
                    for (mime in mimeOptions) {
                        val optionLabel = mime.ifBlank { mimeAutoLabel }
                        val tagSuffix = mime.ifBlank { "none" }.replace("/", "_")
                        ThemedDropdownMenuItem(
                            text = { Text(optionLabel) },
                            onClick = {
                                mimeMenuExpanded = false
                                if (capEditable) {
                                    onDraftChange(draft.withMediaType(mime))
                                }
                            },
                            modifier = Modifier.testTag("parcel_media_mime_option_$tagSuffix"),
                        )
                    }
                }
            }
            ThemedTextField(
                value = draft.mediaDescription,
                onValueChange = { if (capEditable) onDraftChange(draft.withMediaDescription(it)) },
                enabled = capEditable,
                readOnly = !capEditable,
                label = { Text(stringResource(R.string.settings_parcel_admin_media_description)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("parcel_media_desc_input"),
            )
            Column(modifier = Modifier.fillMaxWidth()) {
                ThemedSwitchRow(
                    title = stringResource(R.string.settings_parcel_admin_media_auto_scale),
                    checked = draft.mediaAutoScale,
                    onCheckedChange = { on ->
                        if (canManage) {
                            onDraftChange(draft.withMediaAutoScale(on))
                        }
                    },
                    enabled = canManage,
                    modifier = Modifier.testTag("parcel_media_auto_scale_switch"),
                )
                HorizontalDivider(color = cs.outlineVariant)
                ThemedSwitchRow(
                    title = stringResource(R.string.settings_parcel_admin_media_loop),
                    checked = draft.mediaLoop,
                    onCheckedChange = { on ->
                        if (capEditable) {
                            onDraftChange(draft.withMediaLoop(on))
                        }
                    },
                    enabled = capEditable,
                    modifier = Modifier.testTag("parcel_media_loop_switch"),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ThemedTextField(
                    value = draft.mediaWidthText,
                    onValueChange = { if (capEditable) onDraftChange(draft.withMediaWidthText(it)) },
                    enabled = capEditable,
                    readOnly = !capEditable,
                    label = { Text(stringResource(R.string.settings_parcel_admin_media_width)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier
                        .weight(1f)
                        .worldTextInputFocus(host.worldInput)
                        .testTag("parcel_media_width_input"),
                )
                ThemedTextField(
                    value = draft.mediaHeightText,
                    onValueChange = { if (capEditable) onDraftChange(draft.withMediaHeightText(it)) },
                    enabled = capEditable,
                    readOnly = !capEditable,
                    label = { Text(stringResource(R.string.settings_parcel_admin_media_height)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier
                        .weight(1f)
                        .worldTextInputFocus(host.worldInput)
                        .testTag("parcel_media_height_input"),
                )
            }
        }
    }
}

@Composable
private fun ParcelSearchListingCard(
    host: ViewerHost,
    draft: ParcelEditDraft,
    canManage: Boolean,
    onDraftChange: (ParcelEditDraft) -> Unit,
    onChooseSnapshot: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var categoryMenuExpanded by remember { mutableStateOf(false) }
    val showDirectory = (draft.flags and ParcelFlags.SHOW_DIRECTORY) != 0L

    ThemedSurface(
        shape = MaterialTheme.shapes.medium,
        containerColor = cs.surfaceContainerLow,
        modifier =
        Modifier
            .fillMaxWidth()
            .testTag("parcel_search_listing_card"),
    ) {
        Column(
            modifier =
            Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ThemedSectionTitle(stringResource(R.string.settings_parcel_admin_search_listing_title))
            ThemedSwitchRow(
                title = stringResource(R.string.settings_parcel_admin_search_show_directory),
                checked = showDirectory,
                onCheckedChange = { on ->
                    if (canManage) {
                        val nextFlags =
                            if (on) {
                                draft.flags or ParcelFlags.SHOW_DIRECTORY
                            } else {
                                draft.flags and ParcelFlags.SHOW_DIRECTORY.inv()
                            }
                        onDraftChange(draft.withFlags(nextFlags))
                    }
                },
                enabled = canManage,
                modifier = Modifier.testTag("parcel_search_show_directory_switch"),
            )
            Box(modifier = Modifier.fillMaxWidth()) {
                ThemedSurface(
                    shape = MaterialTheme.shapes.small,
                    containerColor = cs.surfaceContainerLowest,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .audioClickable(
                            enabled = canManage,
                            role = Role.DropdownList,
                            onClick = { categoryMenuExpanded = true },
                        )
                        .testTag("parcel_search_category_dropdown"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_parcel_admin_search_category),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                            Text(
                                text = draft.searchCategory.label,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (canManage) cs.onSurface else cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            imageVector = Icons.Filled.ExpandMore,
                            contentDescription = null,
                            tint = cs.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                ThemedDropdownMenu(
                    expanded = categoryMenuExpanded,
                    onDismissRequest = { categoryMenuExpanded = false },
                ) {
                    for (category in ParcelCategory.entries) {
                        ThemedDropdownMenuItem(
                            text = { Text(category.label) },
                            onClick = {
                                categoryMenuExpanded = false
                                if (canManage) {
                                    onDraftChange(draft.withSearchCategory(category))
                                }
                            },
                            modifier = Modifier.testTag("parcel_search_category_option_${category.code}"),
                        )
                    }
                }
            }
            ParcelTextureSelectorRow(
                host = host,
                label = stringResource(R.string.settings_parcel_admin_search_snapshot),
                textureId = draft.snapshotId,
                canManage = canManage,
                chooseTag = "parcel_search_snapshot_choose",
                clearTag = "parcel_search_snapshot_clear",
                valueTag = "parcel_search_snapshot_value",
                onChoose = onChooseSnapshot,
                onClear = {
                    if (canManage) {
                        onDraftChange(draft.withSnapshotId(null))
                    }
                },
            )
        }
    }
}

@Composable
private fun ParcelAudioPrivacyCard(
    draft: ParcelEditDraft,
    canManage: Boolean,
    hasParcelPropertiesUpdateCap: Boolean,
    onDraftChange: (ParcelEditDraft) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val soundLocalEnabled = (draft.flags and ParcelFlags.SOUND_LOCAL) != 0L
    val parcelVoiceEnabled = (draft.flags and ParcelFlags.ALLOW_VOICE_CHAT) != 0L
    val voiceRestrictedToParcel =
        parcelVoiceEnabled && (draft.flags and ParcelFlags.USE_ESTATE_VOICE_CHAN) == 0L
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant),
        modifier =
        Modifier
            .fillMaxWidth()
            .testTag("parcel_audio_privacy_card"),
    ) {
        Column(
            modifier =
            Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedSectionTitle(stringResource(R.string.settings_parcel_admin_audio_privacy_title))
            if (!hasParcelPropertiesUpdateCap) {
                Text(
                    text = stringResource(R.string.settings_parcel_admin_obscure_cap_unsupported),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.testTag("parcel_obscure_cap_unsupported_note"),
                )
            }
            ThemedSwitchRow(
                title = stringResource(R.string.settings_parcel_admin_obscure_music_title),
                summary = stringResource(R.string.settings_parcel_admin_obscure_music_summary),
                checked = draft.obscureMusic,
                onCheckedChange = { on ->
                    if (canManage && hasParcelPropertiesUpdateCap) {
                        onDraftChange(draft.withObscureMusic(on))
                    }
                },
                enabled = canManage && hasParcelPropertiesUpdateCap,
                modifier = Modifier.testTag("parcel_obscure_music_switch"),
            )
            ThemedSwitchRow(
                title = stringResource(R.string.settings_parcel_admin_obscure_media_title),
                summary = stringResource(R.string.settings_parcel_admin_obscure_media_summary),
                checked = draft.obscureMedia,
                onCheckedChange = { on ->
                    if (canManage && hasParcelPropertiesUpdateCap) {
                        onDraftChange(draft.withObscureMedia(on))
                    }
                },
                enabled = canManage && hasParcelPropertiesUpdateCap,
                modifier = Modifier.testTag("parcel_obscure_media_switch"),
            )
            ThemedSwitchRow(
                title = stringResource(R.string.settings_parcel_admin_sound_local_title),
                summary = stringResource(R.string.settings_parcel_admin_sound_local_summary),
                checked = soundLocalEnabled,
                onCheckedChange = { on ->
                    if (canManage) {
                        val nextFlags =
                            if (on) {
                                draft.flags or ParcelFlags.SOUND_LOCAL
                            } else {
                                draft.flags and ParcelFlags.SOUND_LOCAL.inv()
                            }
                        onDraftChange(draft.withFlags(nextFlags))
                    }
                },
                enabled = canManage,
                modifier = Modifier.testTag("parcel_sound_local_switch"),
            )
            ThemedSwitchRow(
                title = stringResource(R.string.settings_parcel_admin_voice_restrict_title),
                summary = stringResource(R.string.settings_parcel_admin_voice_restrict_summary),
                checked = voiceRestrictedToParcel,
                onCheckedChange = { on ->
                    if (canManage && parcelVoiceEnabled) {
                        val nextFlags =
                            if (on) {
                                draft.flags and ParcelFlags.USE_ESTATE_VOICE_CHAN.inv()
                            } else {
                                draft.flags or ParcelFlags.USE_ESTATE_VOICE_CHAN
                            }
                        onDraftChange(draft.withFlags(nextFlags))
                    }
                },
                enabled = canManage && parcelVoiceEnabled,
                modifier = Modifier.testTag("parcel_voice_restrict_switch"),
            )
        }
    }
}

@Composable
private fun ParcelGroupAccessCard(
    draft: ParcelEditDraft,
    hasAssignedGroup: Boolean,
    groupAccessEnabled: Boolean,
    canManage: Boolean,
    saving: Boolean,
    savingGroupAccess: Boolean,
    onDraftChange: (ParcelEditDraft) -> Unit,
    onApply: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant),
        modifier =
        Modifier
            .fillMaxWidth()
            .testTag("parcel_access_group_card"),
    ) {
        Column(
            modifier =
            Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedSwitchRow(
                title = stringResource(R.string.settings_parcel_admin_allow_group_access),
                summary =
                stringResource(
                    if (hasAssignedGroup) {
                        R.string.settings_parcel_admin_allow_group_access_summary
                    } else {
                        R.string.settings_parcel_admin_allow_group_access_no_group
                    },
                ),
                checked = groupAccessEnabled,
                onCheckedChange = { on ->
                    if (canManage && (hasAssignedGroup || !on)) {
                        val nextFlags =
                            if (on) {
                                draft.flags or ParcelFlags.USE_ACCESS_GROUP
                            } else {
                                draft.flags and ParcelFlags.USE_ACCESS_GROUP.inv()
                            }
                        onDraftChange(draft.withFlags(nextFlags))
                    }
                },
                enabled = canManage && (hasAssignedGroup || groupAccessEnabled),
                modifier = Modifier.testTag("parcel_access_group_switch"),
            )
            ThemedButton(
                onClick = onApply,
                enabled = canManage && !saving && (hasAssignedGroup || groupAccessEnabled),
                modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("parcel_access_group_apply"),
            ) {
                if (savingGroupAccess) {
                    CrystalLoader(
                        modifier = Modifier.size(16.dp).testTag("parcel_access_group_apply_progress"),
                        variant = CrystalLoaderVariant.Inline,
                        bounded = true,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringResource(R.string.settings_parcel_admin_access_pass_apply))
            }
        }
    }
}

@Composable
private fun ParcelAccountVerificationGatesCard(
    draft: ParcelEditDraft,
    canManage: Boolean,
    saving: Boolean,
    savingGates: Boolean,
    onDraftChange: (ParcelEditDraft) -> Unit,
    onApply: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val denyAnonymous = (draft.flags and ParcelFlags.DENY_ANONYMOUS) != 0L
    val denyAgeUnverified = (draft.flags and ParcelFlags.DENY_AGEUNVERIFIED) != 0L
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant),
        modifier =
        Modifier
            .fillMaxWidth()
            .testTag("parcel_access_gates_card"),
    ) {
        Column(
            modifier =
            Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedSectionTitle(stringResource(R.string.settings_parcel_admin_access_gates_title))
            ThemedSwitchRow(
                title = stringResource(R.string.settings_parcel_admin_deny_anonymous_title),
                summary = stringResource(R.string.settings_parcel_admin_deny_anonymous_summary),
                checked = denyAnonymous,
                onCheckedChange = { on ->
                    if (canManage) {
                        val nextFlags =
                            if (on) {
                                draft.flags or ParcelFlags.DENY_ANONYMOUS
                            } else {
                                draft.flags and ParcelFlags.DENY_ANONYMOUS.inv()
                            }
                        onDraftChange(draft.withFlags(nextFlags))
                    }
                },
                enabled = canManage,
                modifier = Modifier.testTag("parcel_access_deny_anonymous_switch"),
            )
            ThemedSwitchRow(
                title = stringResource(R.string.settings_parcel_admin_deny_age_title),
                summary = stringResource(R.string.settings_parcel_admin_deny_age_summary),
                checked = denyAgeUnverified,
                onCheckedChange = { on ->
                    if (canManage) {
                        val nextFlags =
                            if (on) {
                                draft.flags or ParcelFlags.DENY_AGEUNVERIFIED
                            } else {
                                draft.flags and ParcelFlags.DENY_AGEUNVERIFIED.inv()
                            }
                        onDraftChange(draft.withFlags(nextFlags))
                    }
                },
                enabled = canManage,
                modifier = Modifier.testTag("parcel_access_deny_age_switch"),
            )
            ThemedButton(
                onClick = onApply,
                enabled = canManage && !saving,
                modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("parcel_access_gates_apply"),
            ) {
                if (savingGates) {
                    CrystalLoader(
                        modifier = Modifier.size(16.dp).testTag("parcel_access_gates_apply_progress"),
                        variant = CrystalLoaderVariant.Inline,
                        bounded = true,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringResource(R.string.settings_parcel_admin_access_gates_apply))
            }
        }
    }
}

@Composable
private fun ParcelMaturityBadge(
    label: String,
    access: Int?,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val (containerColor, contentColor) = when (access) {
        13 -> cs.primaryContainer to cs.onPrimaryContainer
        21 -> cs.secondaryContainer to cs.onSecondaryContainer
        42 -> cs.errorContainer to cs.onErrorContainer
        else -> cs.surfaceContainerHigh to cs.onSurfaceVariant
    }
    ThemedSurface(
        role = ThemedSurfaceRole.BADGE,
        shape = MaterialTheme.shapes.extraSmall,
        containerColor = containerColor,
        contentColor = contentColor,
        useDefaultBorder = false,
        modifier = modifier
            .semantics(mergeDescendants = true) {}
            .testTag("parcel_maturity_badge"),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun ParcelPrimBreakdownTile(
    label: String,
    count: Int?,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    ThemedSurface(
        role = ThemedSurfaceRole.TILE,
        shape = MaterialTheme.shapes.small,
        containerColor = cs.surfaceContainer,
        modifier = modifier.semantics(mergeDescendants = true) {},
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = count?.toString() ?: "—",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
