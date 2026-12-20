package app.linkpoint.viewer.ui

import android.app.Activity
import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.ui.PlayerView
import app.linkpoint.core.audio.SoundExplorerFilter
import app.linkpoint.core.audio.SoundHistoryEntry
import app.linkpoint.core.audio.SoundSourceCategory
import app.linkpoint.core.audio.StreamUrlResolver
import app.linkpoint.core.audio.filterSoundHistory
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.model.MediaState
import app.linkpoint.core.scene.AssetBlacklistStore
import app.linkpoint.core.scene.AssetBlacklistType
import app.linkpoint.core.scene.CameraFocusTarget
import app.linkpoint.viewer.BackgroundNotificationChannel
import app.linkpoint.viewer.BackgroundNotificationManager
import app.linkpoint.viewer.LocalizedContextProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.audio.AudioSettings
import app.linkpoint.viewer.audio.ParcelAudioState
import app.linkpoint.viewer.audio.SpokenReadoutChannel
import app.linkpoint.viewer.audio.SpokenReadoutEngineStatus
import app.linkpoint.viewer.audio.SpokenReadoutState
import app.linkpoint.viewer.audio.StreamStatus
import app.linkpoint.viewer.audio.UiSoundCategory
import app.linkpoint.viewer.audio.UiSoundEffect
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.StreamBookmark
import app.linkpoint.viewer.data.TrackJournalEntry
import app.linkpoint.viewer.media.MediaPlayerRole
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LinkpointUiAudio
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ResponsiveLazyColumn
import app.linkpoint.viewer.ui.components.ScopedSoundPreviewEffect
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.StatusBadgeTone
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedInlineStatusBanner
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.rememberUiAudioPerformer
import app.linkpoint.viewer.ui.components.resolveUiAudioProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

internal const val SOUND_NOTIFICATIONS_PANEL_KEY = "sound_notifications_panel"

@Composable
private fun ScopedSoundScreenAudioEffects(host: ViewerHost) {
    ScopedSoundPreviewEffect(previewController = host.inventorySoundPreview)
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(host.soundController, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                host.soundController.cancelStereoPanTest()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            host.soundController.cancelStereoPanTest()
        }
    }
}

@Composable
private fun SpatialAndRadarControlsSection(
    cfg: AudioSettings,
    spatialStatus: app.linkpoint.viewer.audio.SpatializerStatus,
    host: ViewerHost,
) {
    val spatialStatusSummary =
        when {
            !spatialStatus.supportedByOs -> {
                stringResource(R.string.world_sound_spatial_status_unsupported)
            }

            !cfg.headTrackedSpatialAudio && spatialStatus.isHeadTrackerAvailable -> {
                stringResource(R.string.world_sound_spatial_status_disabled_earbuds_ready)
            }

            !cfg.headTrackedSpatialAudio -> {
                stringResource(R.string.world_sound_spatial_status_disabled)
            }

            spatialStatus.isActive -> {
                stringResource(R.string.world_sound_spatial_status_active)
            }

            spatialStatus.isAvailable && !spatialStatus.isEnabled -> {
                stringResource(R.string.world_sound_spatial_status_system_disabled)
            }

            else -> {
                stringResource(R.string.world_sound_spatial_status_no_head_tracker)
            }
        }
    ThemedSwitchRow(
        title = stringResource(R.string.world_sound_head_tracked_spatial_audio),
        summary = spatialStatusSummary,
        checked = cfg.headTrackedSpatialAudio,
        onCheckedChange = { on -> host.setAudio { it.copy(headTrackedSpatialAudio = on) } },
        modifier = Modifier.testTag("sound_head_tracked_spatial_switch"),
    )
    SoundRadarModeSelector(
        selectedMode = cfg.soundRadarMode,
        onSelectMode = { mode -> host.setAudio { it.copy(soundRadarMode = mode) } },
        tagPrefix = "sound_radar_mode",
        showSummary = true,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ThemedHudChip(
            label = stringResource(R.string.world_sound_stereo_test),
            icon = Icons.Filled.GraphicEq,
            enabled = cfg.effectiveSoundOn,
            playInteractionSound = false,
            onClick = { host.soundController.playStereoPanTest() },
            modifier = Modifier.testTag("sound_test_stereo"),
        )
    }
}

/**
 * Full Second Life-grade Audio, Streaming, Media & Local Sounds mixer styled natively for all
 * 6 Linkpoint Layout Packs via [ThemedToolPanel].
 */
@Composable
fun SoundScreen(host: ViewerHost) {
    val cfg by host.audioSettings.collectAsState()
    val playing by host.soundController.playing.collectAsState()
    val soundHistory by host.soundController.soundHistory.collectAsState()
    val logPaused by host.soundController.logPaused.collectAsState()
    val previewingSoundId by host.inventorySoundPreview.playingSoundId.collectAsState()
    val blacklistSnapshot by host.assetBlacklist.collectAsState()
    val spatialStatus by host.soundController.spatializerStatus.collectAsState()
    val audio by host.parcelAudio.state.collectAsState()
    val bookmarks by host.parcelAudio.bookmarks.collectAsState()
    val recentTracks by host.parcelAudio.trackJournal.collectAsState()
    val parcel by host.session.parcel.collectAsState()
    val playback by host.session.mediaPlayback.collectAsState()
    val notificationToneUris by host.notificationToneUris.collectAsState()
    val ctx = LocalContext.current
    val performUiAudio = rememberUiAudioPerformer()

    ScopedSoundScreenAudioEffects(host = host)

    var customUrlDraft by remember(audio.customMusicUrl) { mutableStateOf(audio.customMusicUrl) }
    var videoPlayerUrl by remember { mutableStateOf<String?>(null) }
    var pendingClearBucket by remember { mutableStateOf<CacheBucket?>(null) }
    var pendingBookmarkAdd by remember { mutableStateOf<Pair<String, String>?>(null) }
    var pendingBookmarkRename by remember { mutableStateOf<StreamBookmark?>(null) }
    var pendingClearTracks by remember { mutableStateOf(false) }

    val soundListState = rememberLazyListState()
    val pendingSoundTargetKey by host.openSoundTargetKey.collectAsState()
    LaunchedEffect(pendingSoundTargetKey) {
        val targetKey = pendingSoundTargetKey ?: return@LaunchedEffect
        val targetIndex = when (targetKey) {
            SOUND_NOTIFICATIONS_PANEL_KEY -> 5
            else -> -1
        }
        if (targetIndex >= 0) {
            soundListState.animateScrollToItem(targetIndex)
        }
        host.openSoundTargetKey.value = null
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        ResponsiveLazyColumn(
            modifier = Modifier.fillMaxSize(),
            listModifier = Modifier.testTag("sound_mixer_list"),
            maxWidth = 760.dp,
            state = soundListState,
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "voice_sheet") {
                VoiceControlsSheet(host = host)
            }

            item(key = "master_mixer") {
                ThemedToolPanel(
                    title = stringResource(R.string.world_sound_world_audio_master),
                    subtitle =
                    if (cfg.masterMuted) {
                        stringResource(R.string.world_sound_world_audio_muted)
                    } else {
                        stringResource(
                            R.string.world_sound_world_master_percent,
                            (cfg.masterVolume * 100).roundToInt(),
                        )
                    },
                    accentColor =
                    if (cfg.masterMuted) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    headerActions = {
                        ThemedIconButton(
                            onClick = {
                                val nextMuted = !cfg.masterMuted
                                host.setAudio { it.copy(masterMuted = nextMuted) }
                                LinkpointUiAudio.performToggle(performUiAudio, !nextMuted)
                            },
                            modifier = Modifier.defaultMinSize(48.dp, 48.dp).testTag("sound_master_mute"),
                            playInteractionSound = false,
                        ) {
                            Icon(
                                imageVector =
                                if (cfg.masterMuted) {
                                    Icons.AutoMirrored.Filled.VolumeOff
                                } else {
                                    Icons.AutoMirrored.Filled.VolumeUp
                                },
                                contentDescription =
                                if (cfg.masterMuted) {
                                    stringResource(R.string.world_sound_unmute_world_audio)
                                } else {
                                    stringResource(R.string.world_sound_mute_world_audio)
                                },
                            )
                        }
                    },
                ) {
                    ThemedLabeledSlider(
                        label = stringResource(R.string.world_sound_world_master_volume),
                        value = cfg.masterVolume,
                        onValueChange = { v -> host.setAudio { it.copy(masterVolume = v, masterMuted = false) } },
                        enabled = !cfg.masterMuted,
                        unit = SliderValueUnit.PERCENT,
                        sliderModifier = Modifier.testTag("sound_master_slider"),
                    )
                    Text(
                        text = stringResource(R.string.world_sound_world_master_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item(key = "parcel_music_stream") {
                ParcelMusicStreamPanel(
                    host = host,
                    cfg = cfg,
                    audio = audio,
                    parcelMusic = parcel?.musicUrl?.takeIf { it.isNotBlank() },
                    parcelName = parcel?.name?.takeIf { it.isNotBlank() },
                    customUrlDraft = customUrlDraft,
                    onCustomUrlDraftChange = { customUrlDraft = it },
                    bookmarks = bookmarks,
                    recentTracks = recentTracks,
                    ctx = ctx,
                    onRequestBookmarkAdd = { suggested, url -> pendingBookmarkAdd = suggested to url },
                    onRequestBookmarkRename = { bookmark -> pendingBookmarkRename = bookmark },
                    onRequestClearTracks = { pendingClearTracks = true },
                )
            }

            item(key = "local_3d_sounds") {
                ThemedToolPanel(
                    title = stringResource(R.string.world_sound_local_3d_panel_title),
                    subtitle = if (cfg.effectiveSoundOn) {
                        pluralStringResource(R.plurals.world_sound_local_3d_panel_subtitle_active, playing, playing)
                    } else {
                        stringResource(R.string.settings_cellular_data_saver_mode_off)
                    },
                ) {
                    ThemedSwitchRow(
                        title = stringResource(R.string.settings_sound_3d_ambient),
                        summary = stringResource(R.string.world_sound_3d_ambient_summary),
                        checked = cfg.soundOn,
                        onCheckedChange = { on -> host.setAudio { it.copy(soundOn = on) } },
                        modifier = Modifier.testTag("sound_3d_switch"),
                    )
                    ThemedLabeledSlider(
                        label = stringResource(R.string.world_sound_3d_volume_label),
                        value = cfg.soundVolume,
                        onValueChange = { v -> host.setAudio { it.copy(soundVolume = v) } },
                        enabled = cfg.effectiveSoundOn,
                        unit = SliderValueUnit.PERCENT,
                        sliderModifier = Modifier.testTag("sound_3d_slider"),
                    )
                    ThemedSwitchRow(
                        title = stringResource(R.string.settings_sound_spatialize_camera),
                        summary = if (cfg.earsAtCamera) {
                            stringResource(R.string.world_sound_ears_camera_summary)
                        } else {
                            stringResource(R.string.world_sound_ears_avatar_summary)
                        },
                        checked = cfg.earsAtCamera,
                        onCheckedChange = { on -> host.setAudio { it.copy(earsAtCamera = on) } },
                        modifier = Modifier.testTag("sound_ears_camera_switch"),
                    )
                    SpatialAndRadarControlsSection(
                        cfg = cfg,
                        spatialStatus = spatialStatus,
                        host = host,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SoundExplorerSection(
                        entries = soundHistory,
                        activeChannelCount = playing,
                        logPaused = logPaused,
                        previewingSoundId = previewingSoundId,
                        blacklistedSoundIds = blacklistSnapshot.soundIds,
                        permanentBlacklistedSoundIds = blacklistSnapshot.permanentIds,
                        selfAvatarId = host.session.selfId,
                        onTogglePauseLog = { paused -> host.soundController.setLogPaused(paused) },
                        onStopAllSounds = { host.soundController.stopAllSounds() },
                        onPlayLocally = { soundId ->
                            host.sounds.request(soundId)
                            val _ = host.inventorySoundPreview.play(soundId)
                        },
                        onStopLocally = { host.inventorySoundPreview.stop() },
                        onLookAt = { entry ->
                            host.focusCameraTarget.value = CameraFocusTarget(
                                fallbackPosition = entry.worldPosition,
                                localId = entry.objectId?.let { host.session.scene.findByFullId(it)?.localId },
                                fullId = entry.objectId,
                                displayName = entry.label,
                            )
                        },
                        onStopSound = { soundId -> host.soundController.stopSound(soundId) },
                        onBlacklistTemporary = { entry ->
                            val _ = host.derenderTemporary(
                                id = entry.soundId,
                                name = entry.label,
                                type = AssetBlacklistType.SOUND,
                            )
                        },
                        onBlacklistPermanent = { entry ->
                            val _ = host.derenderPermanent(
                                id = entry.soundId,
                                name = entry.label,
                                type = AssetBlacklistType.SOUND,
                            )
                        },
                        onMuteSource = { entry ->
                            val muteTarget = entry.objectId ?: entry.ownerId
                            if (muteTarget != null) {
                                host.session.muteEntity(
                                    id = muteTarget,
                                    name = entry.label,
                                    isObject = entry.sourceCategory == SoundSourceCategory.OBJECT && entry.objectId != null,
                                )
                            }
                        },
                        onCopySoundUuid = { soundId ->
                            val cm = ctx.getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText("Sound UUID", soundId.toString()))
                        },
                    )
                }
            }

            item(key = "local_ui_sounds") {
                val activePack = LocalLinkpointLayout.current
                val activeProfile = resolveUiAudioProfile(
                    navChrome = activePack.navChrome,
                    packThemeEnabled = cfg.uiPackAudioThemeEnabled,
                )
                val packThemeSummary = if (cfg.uiPackAudioThemeEnabled) {
                    stringResource(
                        R.string.sound_ui_pack_theme_summary,
                        stringResource(activeProfile.labelRes),
                        activePack.name,
                    )
                } else {
                    stringResource(R.string.sound_ui_pack_theme_summary_neutral)
                }
                ThemedToolPanel(
                    title = stringResource(R.string.sound_ui_panel_title),
                    subtitle = if (cfg.uiSoundsOn) {
                        stringResource(R.string.sound_ui_panel_subtitle_on, (cfg.uiSoundsVolume * 100).roundToInt())
                    } else {
                        stringResource(R.string.sound_ui_panel_subtitle_off)
                    },
                ) {
                    ThemedSwitchRow(
                        title = stringResource(R.string.sound_ui_chimes_title),
                        summary = stringResource(R.string.sound_ui_chimes_summary),
                        checked = cfg.uiSoundsOn,
                        onCheckedChange = { on -> host.setAudio { it.copy(uiSoundsOn = on) } },
                        modifier = Modifier.testTag("sound_ui_switch"),
                    )
                    ThemedLabeledSlider(
                        label = stringResource(R.string.sound_ui_chimes_volume_label),
                        value = cfg.uiSoundsVolume,
                        onValueChange = { v -> host.setAudio { it.copy(uiSoundsVolume = v) } },
                        enabled = cfg.uiSoundsOn,
                        unit = SliderValueUnit.PERCENT,
                        sliderModifier = Modifier.testTag("sound_ui_slider"),
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    ThemedSectionTitle(stringResource(R.string.sound_ui_categories_section))
                    ThemedSwitchRow(
                        title = stringResource(R.string.sound_ui_category_chat_title),
                        summary = stringResource(R.string.sound_ui_category_chat_summary),
                        checked = cfg.chatSoundsOn,
                        onCheckedChange = { on -> host.setAudio { it.withCategoryEnabled(UiSoundCategory.CHAT, on) } },
                        modifier = Modifier.testTag("sound_category_chat"),
                    )
                    ThemedSwitchRow(
                        title = stringResource(R.string.sound_ui_category_im_groups_title),
                        summary = stringResource(R.string.sound_ui_category_im_groups_summary),
                        checked = cfg.imAndGroupSoundsOn,
                        onCheckedChange = { on -> host.setAudio { it.withCategoryEnabled(UiSoundCategory.IM_AND_GROUPS, on) } },
                        modifier = Modifier.testTag("sound_category_im_groups"),
                    )
                    ThemedSwitchRow(
                        title = stringResource(R.string.sound_ui_category_inventory_title),
                        summary = stringResource(R.string.sound_ui_category_inventory_summary),
                        checked = cfg.inventoryAndCommerceSoundsOn,
                        onCheckedChange = { on ->
                            host.setAudio { it.withCategoryEnabled(UiSoundCategory.INVENTORY_AND_COMMERCE, on) }
                        },
                        modifier = Modifier.testTag("sound_category_inventory_commerce"),
                    )
                    ThemedSwitchRow(
                        title = stringResource(R.string.sound_ui_category_world_title),
                        summary = stringResource(R.string.sound_ui_category_world_summary),
                        checked = cfg.worldEventSoundsOn,
                        onCheckedChange = { on -> host.setAudio { it.withCategoryEnabled(UiSoundCategory.WORLD_EVENTS, on) } },
                        modifier = Modifier.testTag("sound_category_world_events"),
                    )
                    ThemedSwitchRow(
                        title = stringResource(R.string.sound_ui_category_camera_title),
                        summary = stringResource(R.string.sound_ui_category_camera_summary),
                        checked = cfg.cameraAndUiSoundsOn,
                        onCheckedChange = { on -> host.setAudio { it.withCategoryEnabled(UiSoundCategory.CAMERA_AND_UI, on) } },
                        modifier = Modifier.testTag("sound_category_camera_ui"),
                    )
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                    )
                    ThemedSwitchRow(
                        title = stringResource(R.string.sound_ui_interaction_cues_title),
                        summary = stringResource(R.string.sound_ui_interaction_cues_summary),
                        checked = cfg.uiInteractionSoundsOn,
                        enabled = cfg.effectiveUiOn,
                        onCheckedChange = { on -> host.setAudio { it.copy(uiInteractionSoundsOn = on) } },
                        modifier = Modifier.testTag("sound_ui_interaction_switch"),
                    )
                    ThemedSwitchRow(
                        title = stringResource(R.string.sound_ui_pack_theme_title),
                        summary = packThemeSummary,
                        checked = cfg.uiPackAudioThemeEnabled,
                        enabled = cfg.effectiveUiInteractionOn,
                        onCheckedChange = { on -> host.setAudio { it.copy(uiPackAudioThemeEnabled = on) } },
                        modifier = Modifier.testTag("sound_ui_pack_theme_switch"),
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    ThemedSectionTitle(stringResource(R.string.sound_ui_preview_section))
                    val silentToneLabel = stringResource(R.string.sound_notif_tone_silent)
                    val chatToneSilent = Prefs.isSilentNotificationTone(
                        notificationToneUris[BackgroundNotificationChannel.LOCAL_CHAT],
                    )
                    val imToneSilent = Prefs.isSilentNotificationTone(
                        notificationToneUris[BackgroundNotificationChannel.PRIVATE_IM],
                    )
                    val offerToneSilent = Prefs.isSilentNotificationTone(
                        notificationToneUris[BackgroundNotificationChannel.INVENTORY_OFFERS],
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemedHudChip(
                            label = stringResource(R.string.sound_ui_preview_chat),
                            icon = if (chatToneSilent) Icons.AutoMirrored.Filled.VolumeOff else Icons.Filled.PlayArrow,
                            onClick = {
                                host.stopNotificationTonePreview()
                                host.uiSounds.playPreview(UiSoundEffect.CHAT_MESSAGE)
                            },
                            enabled = cfg.effectiveUiOn && !chatToneSilent,
                            stateDescription = if (chatToneSilent) silentToneLabel else null,
                            playInteractionSound = false,
                            modifier = Modifier.testTag("sound_test_chat"),
                        )
                        ThemedHudChip(
                            label = stringResource(R.string.sound_ui_preview_im),
                            icon = if (imToneSilent) Icons.AutoMirrored.Filled.VolumeOff else Icons.Filled.PlayArrow,
                            onClick = {
                                host.stopNotificationTonePreview()
                                host.uiSounds.playPreview(UiSoundEffect.IM_RECEIVED)
                            },
                            enabled = cfg.effectiveUiOn && !imToneSilent,
                            stateDescription = if (imToneSilent) silentToneLabel else null,
                            playInteractionSound = false,
                            modifier = Modifier.testTag("sound_test_im"),
                        )
                        ThemedHudChip(
                            label = stringResource(R.string.sound_ui_preview_offer),
                            icon = if (offerToneSilent) Icons.AutoMirrored.Filled.VolumeOff else Icons.Filled.PlayArrow,
                            onClick = {
                                host.stopNotificationTonePreview()
                                host.uiSounds.playPreview(UiSoundEffect.OFFER_RECEIVED)
                            },
                            enabled = cfg.effectiveUiOn && !offerToneSilent,
                            stateDescription = if (offerToneSilent) silentToneLabel else null,
                            playInteractionSound = false,
                            modifier = Modifier.testTag("sound_test_offer"),
                        )
                        ThemedHudChip(
                            label = stringResource(R.string.sound_ui_preview_payment),
                            icon = Icons.Filled.PlayArrow,
                            onClick = {
                                host.stopNotificationTonePreview()
                                host.uiSounds.playPreview(UiSoundEffect.PAYMENT)
                            },
                            enabled = cfg.effectiveUiOn,
                            playInteractionSound = false,
                            modifier = Modifier.testTag("sound_test_payment"),
                        )
                        ThemedHudChip(
                            label = stringResource(R.string.sound_ui_preview_teleport),
                            icon = Icons.Filled.PlayArrow,
                            onClick = {
                                host.stopNotificationTonePreview()
                                host.uiSounds.playPreview(UiSoundEffect.TELEPORT)
                            },
                            enabled = cfg.effectiveUiOn,
                            playInteractionSound = false,
                            modifier = Modifier.testTag("sound_test_tp"),
                        )
                        ThemedHudChip(
                            label = stringResource(R.string.sound_ui_preview_shutter),
                            icon = Icons.Filled.PlayArrow,
                            onClick = {
                                host.stopNotificationTonePreview()
                                host.uiSounds.playPreview(UiSoundEffect.SNAPSHOT_SHUTTER)
                            },
                            enabled = cfg.effectiveUiOn,
                            playInteractionSound = false,
                            modifier = Modifier.testTag("sound_test_shutter"),
                        )
                        ThemedHudChip(
                            label = stringResource(R.string.sound_preview_tab_drawer_cue),
                            onClick = {
                                host.stopNotificationTonePreview()
                                host.uiSounds.playInteraction(
                                    sound = UiInteractionSound.DRAWER_OPEN,
                                    navChrome = activePack.navChrome,
                                    userInitiated = true,
                                )
                            },
                            enabled = cfg.effectiveUiInteractionOn,
                            playInteractionSound = false,
                            modifier = Modifier.testTag("sound_test_tab_drawer"),
                        )
                        ThemedHudChip(
                            label = stringResource(R.string.sound_preview_pack_switch_cue),
                            onClick = {
                                host.stopNotificationTonePreview()
                                host.uiSounds.playInteraction(
                                    sound = UiInteractionSound.LAYOUT_SWITCH,
                                    navChrome = activePack.navChrome,
                                    userInitiated = true,
                                )
                            },
                            enabled = cfg.effectiveUiInteractionOn,
                            playInteractionSound = false,
                            modifier = Modifier.testTag("sound_test_pack_switch"),
                        )
                    }
                }
            }

            item(key = SOUND_NOTIFICATIONS_PANEL_KEY) {
                NotificationAlertsAndTonesPanel(host = host)
            }

            item(key = "spoken_readout") {
                SpokenReadoutPanel(host = host)
            }

            item(key = "parcel_media") {
                val media = audio.media
                ThemedToolPanel(
                    title = stringResource(R.string.world_sound_parcel_media_panel_title),
                    subtitle =
                    if (media ==
                        null
                    ) {
                        stringResource(R.string.world_sound_parcel_media_none_subtitle)
                    } else {
                        statusText(audio.mediaStatus, audio.mediaMessage, cfg.effectiveMediaOn)
                    },
                ) {
                    ThemedSwitchRow(
                        title = stringResource(R.string.settings_sound_parcel_media),
                        checked = cfg.mediaOn,
                        onCheckedChange = { on -> host.setAudio { it.copy(mediaOn = on) } },
                        modifier = Modifier.testTag("sound_media_switch"),
                    )
                    ThemedLabeledSlider(
                        label = stringResource(R.string.world_sound_parcel_media_volume_label),
                        value = cfg.mediaVolume,
                        onValueChange = { v -> host.setAudio { it.copy(mediaVolume = v) } },
                        enabled = cfg.effectiveMediaOn,
                        unit = SliderValueUnit.PERCENT,
                        sliderModifier = Modifier.testTag("sound_media_slider"),
                    )
                    if (media == null) {
                        Text(
                            stringResource(R.string.world_sound_this_parcel_has_no_media),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        if (media.description.isNotBlank()) {
                            Text(
                                media.description,
                                style = MaterialTheme.typography.titleSmall,
                            )
                        }
                        Text(
                            media.url.ifBlank {
                                stringResource(R.string.world_sound_texture_only_no_url)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val kind =
                            when {
                                media.isAudioOnly -> stringResource(R.string.world_sound_media_kind_audio)
                                media.type.isNotBlank() -> media.type
                                else -> stringResource(R.string.world_sound_media_kind_video_or_web)
                            }
                        val size = if (media.width > 0 && media.height > 0) " · ${media.width}×${media.height}" else ""
                        Text(
                            if (media.loop) {
                                stringResource(R.string.world_sound_media_meta_loops, "$kind$size")
                            } else {
                                "$kind$size"
                            },
                            style = MaterialTheme.typography.labelSmall,
                        )
                        Text(
                            stringResource(
                                R.string.world_sound_region_command,
                                when (playback.state) {
                                    MediaState.PLAYING -> stringResource(R.string.world_sound_state_playing)
                                    MediaState.PAUSED -> stringResource(R.string.world_sound_state_paused)
                                    MediaState.STOPPED -> stringResource(R.string.world_sound_state_stopped)
                                },
                            ) +
                                if (playback.timeSeconds > 0f) {
                                    stringResource(R.string.world_sound_region_command_at_seconds, playback.timeSeconds)
                                } else {
                                    ""
                                },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.linkpointPoliteStatus(),
                        )
                        if (media.isAudioOnly && media.url.isNotBlank()) {
                            val isMediaPlaying = audio.isMediaPlaying
                            ThemedButton(
                                onClick = { host.parcelAudio.toggleMediaPlayback() },
                                modifier =
                                Modifier
                                    .defaultMinSize(
                                        minHeight = 48.dp,
                                    ).testTag("sound_media_toggle_play"),
                            ) {
                                Icon(
                                    if (isMediaPlaying) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                                    contentDescription = null,
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    if (isMediaPlaying) {
                                        stringResource(R.string.world_sound_stop_media)
                                    } else {
                                        stringResource(R.string.world_sound_play_media)
                                    },
                                )
                            }
                        } else if (media.url.isNotBlank()) {
                            val isVideo = isLikelyVideoUrl(media.url, media.type)
                            val externalUrl = validatedExternalParcelMediaUrl(media.url)
                            if (isVideo || externalUrl != null) {
                                ThemedFlowActionRow {
                                    if (isVideo) {
                                        ThemedButton(
                                            onClick = { videoPlayerUrl = media.url },
                                            modifier =
                                            Modifier
                                                .defaultMinSize(
                                                    minHeight = 48.dp,
                                                ).testTag("sound_media_play_video"),
                                        ) {
                                            Icon(Icons.Filled.PlayArrow, contentDescription = null)
                                            Spacer(Modifier.width(4.dp))
                                            Text(stringResource(R.string.world_sound_watch_in_app))
                                        }
                                    }
                                    if (externalUrl != null) {
                                        ThemedButton(
                                            onClick = {
                                                val safeUrl = validatedExternalParcelMediaUrl(media.url)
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
                                            modifier =
                                            Modifier
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag("sound_media_open_externally"),
                                            variant = ThemedButtonVariant.OUTLINED,
                                        ) {
                                            Text(stringResource(R.string.world_sound_open_externally))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "audio_streaming_cache") {
                AudioStreamingCachePanel(
                    host = host,
                    onRequestClearBucket = { pendingClearBucket = it },
                )
            }
        }
    }

    pendingClearBucket?.let { bucket ->
        ConfirmDestructiveDialog(
            title = stringResource(R.string.settings_cache_confirm_clear_bucket_title, stringResource(bucket.labelRes())),
            message = stringResource(R.string.settings_cache_confirm_clear_bucket_message, stringResource(bucket.labelRes())),
            confirmLabel = stringResource(R.string.settings_cache_settings_clear),
            onConfirm = {
                pendingClearBucket = null
                host.clearCacheBucket(bucket)
            },
            onDismiss = { pendingClearBucket = null },
            confirmTestTag = "sound_clear_cache_confirm",
        )
    }

    videoPlayerUrl?.let { url ->
        ParcelVideoPlayerDialog(host = host, url = url, volume = cfg.effectiveMediaVolume, onDismiss = {
            videoPlayerUrl =
                null
        })
    }

    SoundStreamLibraryDialogs(
        pendingBookmarkAdd = pendingBookmarkAdd,
        pendingBookmarkRename = pendingBookmarkRename,
        pendingClearTracks = pendingClearTracks,
        onConfirmAdd = { label, url ->
            val _ = host.parcelAudio.addBookmark(label = label, url = url)
            pendingBookmarkAdd = null
        },
        onDismissAdd = { pendingBookmarkAdd = null },
        onConfirmRename = { bookmark, newLabel ->
            val _ = host.parcelAudio.renameBookmark(bookmark.id, newLabel)
            pendingBookmarkRename = null
        },
        onDismissRename = { pendingBookmarkRename = null },
        onConfirmClearTracks = {
            host.parcelAudio.clearTrackJournal()
            pendingClearTracks = false
        },
        onDismissClearTracks = { pendingClearTracks = false },
    )
}

@Composable
private fun ParcelMusicStreamPanel(
    host: ViewerHost,
    cfg: AudioSettings,
    audio: ParcelAudioState,
    parcelMusic: String?,
    parcelName: String?,
    customUrlDraft: String,
    onCustomUrlDraftChange: (String) -> Unit,
    bookmarks: List<StreamBookmark>,
    recentTracks: List<TrackJournalEntry>,
    ctx: Context,
    onRequestBookmarkAdd: (String, String) -> Unit,
    onRequestBookmarkRename: (StreamBookmark) -> Unit,
    onRequestClearTracks: () -> Unit,
) {
    val activeUrl = audio.activeMusicUrl
    val meta = audio.musicMeta
    val musicStatusLabel = statusText(audio.music, audio.musicMessage, cfg.effectiveMusicOn)
    ThemedToolPanel(
        title = stringResource(R.string.world_sound_parcel_music_title),
        subtitle = buildString {
            append(musicStatusLabel)
            meta.bitrateKbps?.let { append(" · $it kbps") }
        },
        accentColor = MaterialTheme.colorScheme.secondary,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ThemedSwitchRow(
                title = stringResource(R.string.settings_sound_music_stream_title),
                summary = stringResource(R.string.settings_sound_music_stream_summary),
                checked = cfg.musicOn,
                onCheckedChange = { on -> host.setAudio { it.copy(musicOn = on) } },
                modifier =
                Modifier
                    .weight(1f)
                    .testTag("sound_music_switch"),
            )
            if (activeUrl != null) {
                ThemedIconButton(
                    onClick = { host.parcelAudio.reconnectMusic() },
                    modifier = Modifier.defaultMinSize(48.dp, 48.dp).testTag("sound_music_reconnect"),
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.settings_sound_reconnect_stream_cd))
                }
            }
        }
        if (audio.meteredPaused) {
            ThemedInlineStatusBanner(
                message = stringResource(R.string.sound_metered_audio_paused_notice),
                tone = StatusBadgeTone.WARNING,
                icon = Icons.Filled.Info,
                liveRegionMode = LiveRegionMode.Polite,
                modifier = Modifier.testTag("sound_metered_paused_banner"),
                bottomAction = {
                    ThemedButton(
                        onClick = { host.parcelAudio.allowPlaybackOnMeteredNetwork() },
                        variant = ThemedButtonVariant.PRIMARY,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("sound_metered_play_anyway"),
                    ) {
                        Text(stringResource(R.string.sound_metered_audio_play_anyway))
                    }
                },
            )
        }
        ThemedLabeledSlider(
            label = stringResource(R.string.world_sound_music_volume_label),
            value = cfg.musicVolume,
            onValueChange = { v -> host.setAudio { it.copy(musicVolume = v) } },
            enabled = cfg.effectiveMusicOn,
            unit = SliderValueUnit.PERCENT,
            sliderModifier = Modifier.testTag("sound_music_slider"),
        )
        Text(
            text = stringResource(R.string.world_sound_stream_status, musicStatusLabel),
            style = MaterialTheme.typography.labelSmall,
            color =
            if (audio.music == StreamStatus.ERROR) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.linkpointPoliteStatus(),
        )
        if (!meta.nowPlaying.isNullOrBlank() || !meta.station.isNullOrBlank()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Filled.MusicNote,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Column {
                    meta.nowPlaying?.let {
                        Text(
                            it,
                            style =
                            MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    meta.station?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        ActiveTrackQuickActions(
            nowPlaying = meta.nowPlaying,
            station = meta.station,
            activeUrl = activeUrl,
            onCopy = { title -> copyTrackTitle(ctx, title) },
            onShare = { title, station -> shareTrackTitle(ctx, title, station) },
            onSearch = { title -> searchTrackTitle(ctx, title) },
            onBookmarkStream = { url ->
                val suggested = meta.station?.takeIf { it.isNotBlank() }
                    ?: parcelName?.takeIf { it.isNotBlank() }
                    ?: ""
                onRequestBookmarkAdd(suggested, url)
            },
        )
        Text(
            text =
            when {
                audio.customMusicUrl.isNotBlank() -> {
                    stringResource(R.string.world_sound_custom_override_url, audio.customMusicUrl)
                }

                parcelMusic != null -> {
                    stringResource(R.string.world_sound_parcel_stream_url, parcelMusic)
                }

                else -> {
                    stringResource(R.string.world_sound_no_music_stream_hint)
                }
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        val isInvalidUrl =
            customUrlDraft.isNotBlank() && !StreamUrlResolver.isPlayableHttpUrl(customUrlDraft)
        val customStreamError =
            if (isInvalidUrl) {
                stringResource(R.string.world_sound_enter_an_http_or_https)
            } else {
                null
            }
        ThemedTextField(
            value = customUrlDraft,
            onValueChange = onCustomUrlDraftChange,
            label = { Text(stringResource(R.string.world_sound_custom_stream_url_override_optional)) },
            placeholder = { Text(stringResource(R.string.world_sound_https_stream_example_com_listen)) },
            singleLine = true,
            isError = isInvalidUrl,
            errorMessage = customStreamError,
            supportingText = {
                if (customStreamError != null) {
                    Text(
                        text = customStreamError,
                        modifier = Modifier.linkpointPoliteStatus(),
                    )
                }
            },
            modifier = Modifier.fillMaxWidth().testTag("sound_custom_stream_input"),
        )
        ThemedFlowActionRow {
            ThemedButton(
                enabled =
                customUrlDraft.isNotBlank() &&
                    StreamUrlResolver.isPlayableHttpUrl(customUrlDraft),
                onClick = { host.parcelAudio.setCustomMusicUrl(customUrlDraft) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("sound_custom_stream_play"),
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.world_sound_play_stream))
            }
            ThemedButton(
                enabled =
                customUrlDraft.isNotBlank() &&
                    StreamUrlResolver.isPlayableHttpUrl(customUrlDraft),
                onClick = { onRequestBookmarkAdd("", customUrlDraft.trim()) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("sound_custom_stream_bookmark"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Icon(Icons.Filled.Bookmark, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.world_sound_save_bookmark))
            }
            if (audio.customMusicUrl.isNotBlank()) {
                ThemedButton(
                    onClick = {
                        onCustomUrlDraftChange("")
                        host.parcelAudio.setCustomMusicUrl("")
                    },
                    modifier =
                    Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("sound_custom_stream_clear"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Text(stringResource(R.string.world_sound_use_parcel_stream))
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        StreamBookmarksSection(
            bookmarks = bookmarks,
            onPlay = { bookmark -> val _ = host.parcelAudio.playBookmark(bookmark.id) },
            onRename = onRequestBookmarkRename,
            onDelete = { bookmark -> val _ = host.parcelAudio.removeBookmark(bookmark.id) },
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        RecentTracksSection(
            tracks = recentTracks,
            onCopy = { entry -> copyTrackTitle(ctx, entry.title) },
            onShare = { entry -> shareTrackTitle(ctx, entry.title, entry.station) },
            onSearch = { entry -> searchTrackTitle(ctx, entry.title) },
            onRequestClear = onRequestClearTracks,
        )
    }
}

private fun copyTrackTitle(ctx: Context, title: String) {
    val clean = title.trim()
    if (clean.isEmpty()) return
    val cm = ctx.getSystemService(ClipboardManager::class.java)
    cm?.setPrimaryClip(
        ClipData.newPlainText(
            LocalizedContextProvider.wrap(ctx).getString(R.string.world_sound_track_copy),
            clean,
        ),
    )
}

private fun shareTrackTitle(ctx: Context, title: String, station: String?) {
    val cleanTitle = title.trim()
    if (cleanTitle.isEmpty()) return
    val cleanStation = station?.trim()?.takeIf { it.isNotEmpty() }
    val shareText = if (cleanStation != null) "$cleanTitle · $cleanStation" else cleanTitle
    val chooserTitle = LocalizedContextProvider.wrap(ctx).getString(R.string.world_sound_track_share_chooser)
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, shareText)
    }
    val chooser = Intent.createChooser(sendIntent, chooserTitle).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        ctx.startActivity(chooser)
    } catch (_: ActivityNotFoundException) {
        // No share handler installed on this device.
    } catch (_: SecurityException) {
        // Ignore restricted activity launch failures.
    }
}

private fun searchTrackTitle(ctx: Context, title: String) {
    val cleanTitle = title.trim()
    if (cleanTitle.isEmpty()) return
    val searchIntent = Intent(Intent.ACTION_WEB_SEARCH).apply {
        putExtra(SearchManager.QUERY, cleanTitle)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        ctx.startActivity(searchIntent)
        return
    } catch (_: ActivityNotFoundException) {
        // Fall back to a browser search intent below.
    } catch (_: SecurityException) {
        // Fall back to a browser search intent below.
    }
    val fallbackIntent = Intent(
        Intent.ACTION_VIEW,
        "https://www.google.com/search?q=${Uri.encode(cleanTitle)}".toUri(),
    ).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        ctx.startActivity(fallbackIntent)
    } catch (_: ActivityNotFoundException) {
        // No browser installed on this device.
    } catch (_: SecurityException) {
        // Ignore restricted activity launch failures.
    }
}

@Composable
private fun ActiveTrackQuickActions(
    nowPlaying: String?,
    station: String?,
    activeUrl: String?,
    onCopy: (String) -> Unit,
    onShare: (String, String?) -> Unit,
    onSearch: (String) -> Unit,
    onBookmarkStream: (String) -> Unit,
) {
    val cleanTrack = nowPlaying?.trim()?.takeIf { it.isNotEmpty() }
    val playableUrl = activeUrl?.trim()?.takeIf { StreamUrlResolver.isPlayableHttpUrl(it) }
    if (cleanTrack == null && playableUrl == null) return

    ThemedFlowActionRow {
        if (cleanTrack != null) {
            ThemedHudChip(
                label = stringResource(R.string.world_sound_track_copy),
                icon = Icons.Filled.ContentCopy,
                onClick = { onCopy(cleanTrack) },
                modifier = Modifier.testTag("sound_track_copy"),
            )
            ThemedHudChip(
                label = stringResource(R.string.world_sound_track_share),
                icon = Icons.Filled.Share,
                onClick = { onShare(cleanTrack, station) },
                modifier = Modifier.testTag("sound_track_share"),
            )
            ThemedHudChip(
                label = stringResource(R.string.world_sound_track_search),
                icon = Icons.Filled.Search,
                onClick = { onSearch(cleanTrack) },
                modifier = Modifier.testTag("sound_track_search"),
            )
        }
        if (playableUrl != null) {
            ThemedHudChip(
                label = stringResource(R.string.world_sound_bookmark_stream),
                icon = Icons.Filled.Bookmark,
                onClick = { onBookmarkStream(playableUrl) },
                modifier = Modifier.testTag("sound_track_bookmark_stream"),
            )
        }
    }
}

@Composable
private fun StreamBookmarksSection(
    bookmarks: List<StreamBookmark>,
    onPlay: (StreamBookmark) -> Unit,
    onRename: (StreamBookmark) -> Unit,
    onDelete: (StreamBookmark) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("sound_bookmarks_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ThemedSectionTitle(stringResource(R.string.world_sound_bookmarks_title))
        if (bookmarks.isEmpty()) {
            Text(
                text = stringResource(R.string.world_sound_bookmarks_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            bookmarks.forEach { bookmark ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("sound_bookmark_row_${bookmark.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = bookmark.label,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = bookmark.url,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    ThemedIconButton(
                        onClick = { onPlay(bookmark) },
                        modifier = Modifier
                            .defaultMinSize(48.dp, 48.dp)
                            .testTag("sound_bookmark_play_${bookmark.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = stringResource(R.string.world_sound_bookmark_play_cd, bookmark.label),
                        )
                    }
                    ThemedIconButton(
                        onClick = { onRename(bookmark) },
                        modifier = Modifier
                            .defaultMinSize(48.dp, 48.dp)
                            .testTag("sound_bookmark_rename_${bookmark.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = stringResource(R.string.world_sound_bookmark_rename_cd, bookmark.label),
                        )
                    }
                    ThemedIconButton(
                        onClick = { onDelete(bookmark) },
                        modifier = Modifier
                            .defaultMinSize(48.dp, 48.dp)
                            .testTag("sound_bookmark_delete_${bookmark.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = stringResource(R.string.world_sound_bookmark_delete_cd, bookmark.label),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentTracksSection(
    tracks: List<TrackJournalEntry>,
    onCopy: (TrackJournalEntry) -> Unit,
    onShare: (TrackJournalEntry) -> Unit,
    onSearch: (TrackJournalEntry) -> Unit,
    onRequestClear: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("sound_recent_tracks_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            ThemedSectionTitle(
                title = stringResource(R.string.world_sound_recent_tracks_title),
                modifier = Modifier.weight(1f),
            )
            if (tracks.isNotEmpty()) {
                ThemedButton(
                    onClick = onRequestClear,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("sound_recent_tracks_clear"),
                ) {
                    Text(stringResource(R.string.world_sound_recent_tracks_clear))
                }
            }
        }
        if (tracks.isEmpty()) {
            Text(
                text = stringResource(R.string.world_sound_recent_tracks_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            tracks.take(25).forEach { entry ->
                val metaParts = buildList {
                    entry.station?.takeIf { it.isNotBlank() }?.let { add(it) }
                    val location = listOfNotNull(
                        entry.parcelName?.takeIf { it.isNotBlank() },
                        entry.regionName?.takeIf { it.isNotBlank() },
                    ).distinct().joinToString(" · ")
                    if (location.isNotEmpty()) add(location)
                    val formattedTime = if (entry.recordedAtMs <= 0L) {
                        "—"
                    } else {
                        runCatching {
                            LocaleFormatters.formatLocalizedTime(
                                timestampMs = entry.recordedAtMs,
                                zoneId = ZoneId.systemDefault(),
                                locale = Locale.getDefault(),
                            )
                        }.getOrDefault("—")
                    }
                    add(formattedTime)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("sound_recent_track_row_${entry.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = entry.title,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = metaParts.joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    ThemedIconButton(
                        onClick = { onCopy(entry) },
                        modifier = Modifier
                            .defaultMinSize(48.dp, 48.dp)
                            .testTag("sound_recent_track_copy_${entry.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = stringResource(R.string.world_sound_track_copy_cd, entry.title),
                        )
                    }
                    ThemedIconButton(
                        onClick = { onShare(entry) },
                        modifier = Modifier
                            .defaultMinSize(48.dp, 48.dp)
                            .testTag("sound_recent_track_share_${entry.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Share,
                            contentDescription = stringResource(R.string.world_sound_track_share_cd, entry.title),
                        )
                    }
                    ThemedIconButton(
                        onClick = { onSearch(entry) },
                        modifier = Modifier
                            .defaultMinSize(48.dp, 48.dp)
                            .testTag("sound_recent_track_search_${entry.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = stringResource(R.string.world_sound_track_search_cd, entry.title),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SoundStreamLibraryDialogs(
    pendingBookmarkAdd: Pair<String, String>?,
    pendingBookmarkRename: StreamBookmark?,
    pendingClearTracks: Boolean,
    onConfirmAdd: (String, String) -> Unit,
    onDismissAdd: () -> Unit,
    onConfirmRename: (StreamBookmark, String) -> Unit,
    onDismissRename: () -> Unit,
    onConfirmClearTracks: () -> Unit,
    onDismissClearTracks: () -> Unit,
) {
    pendingBookmarkAdd?.let { (suggestedLabel, url) ->
        BookmarkEditDialog(
            title = stringResource(R.string.world_sound_bookmark_dialog_add_title),
            initialLabel = suggestedLabel,
            urlSubtitle = url,
            onConfirm = { label -> onConfirmAdd(label, url) },
            onDismiss = onDismissAdd,
        )
    }

    pendingBookmarkRename?.let { bookmark ->
        BookmarkEditDialog(
            title = stringResource(R.string.world_sound_bookmark_dialog_rename_title),
            initialLabel = bookmark.label,
            urlSubtitle = bookmark.url,
            onConfirm = { newLabel -> onConfirmRename(bookmark, newLabel) },
            onDismiss = onDismissRename,
        )
    }

    if (pendingClearTracks) {
        ConfirmDestructiveDialog(
            title = stringResource(R.string.world_sound_recent_tracks_clear_title),
            message = stringResource(R.string.world_sound_recent_tracks_clear_message),
            confirmLabel = stringResource(R.string.world_sound_recent_tracks_clear),
            onConfirm = onConfirmClearTracks,
            onDismiss = onDismissClearTracks,
            confirmTestTag = "sound_recent_tracks_clear_confirm",
        )
    }
}

@Composable
private fun BookmarkEditDialog(
    title: String,
    initialLabel: String,
    urlSubtitle: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var labelDraft by remember(initialLabel, urlSubtitle) { mutableStateOf(initialLabel) }
    ThemedDialog(
        title = title,
        subtitle = urlSubtitle,
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("sound_bookmark_edit_dialog"),
        confirmButton = {
            ThemedButton(
                onClick = { onConfirm(labelDraft) },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("sound_bookmark_dialog_save"),
            ) {
                Text(stringResource(R.string.world_sound_bookmark_save_action))
            }
        },
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("sound_bookmark_dialog_cancel"),
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    ) {
        ThemedTextField(
            value = labelDraft,
            onValueChange = { labelDraft = it },
            label = { Text(stringResource(R.string.world_sound_bookmark_label_field)) },
            placeholder = { Text(stringResource(R.string.world_sound_bookmark_label_placeholder)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("sound_bookmark_label_input"),
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
internal fun ParcelVideoPlayerDialog(
    host: ViewerHost,
    url: String,
    volume: Float,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val activeGridCacheKey by host.activeGridCacheKey.collectAsState()
    val streamingCacheGeneration by host.streamingCacheGeneration.collectAsState()
    var errorMessage by remember(url, activeGridCacheKey, streamingCacheGeneration) {
        mutableStateOf<String?>(null)
    }
    val exo =
        remember(url, activeGridCacheKey, streamingCacheGeneration) {
            val dsFactory =
                host.streamingCache.buildMediaDataSourceFactory(
                    "Linkpoint-Android/2.0 (SecondLife; ExoPlayer/Media3)",
                )
            host.mediaPlayerFactory
                .createPlayer(
                    context = ctx,
                    role = MediaPlayerRole.VIDEO_OVERLAY,
                    dataSourceFactory = dsFactory,
                ).apply {
                    this.volume = volume.coerceIn(0f, 1f)
                    addListener(
                        object : Player.Listener {
                            override fun onPlayerError(error: PlaybackException) {
                                var cur: Throwable? = error
                                var code: Int? = null
                                while (cur != null) {
                                    if (cur is HttpDataSource.InvalidResponseCodeException) {
                                        code = cur.responseCode
                                        break
                                    }
                                    cur = cur.cause
                                }
                                errorMessage =
                                    if (code != null) {
                                        LocalizedContextProvider.wrap(ctx).getString(
                                            R.string.world_sound_video_stream_unavailable_http,
                                            code,
                                        )
                                    } else {
                                        LocalizedContextProvider.wrap(ctx).getString(
                                            R.string.world_sound_video_playback_error,
                                            error.errorCodeName,
                                        )
                                    }
                            }
                        },
                    )
                    setMediaItem(MediaItem.fromUri(url.toUri()))
                    playWhenReady = true
                    prepare()
                }
        }
    BindExoPlayerOverlayAudio(
        player = exo,
        targetVolume = volume,
        audioFocusCoordinator = host.audioFocusCoordinator,
    )
    DisposableEffect(exo) {
        onDispose {
            if (host.mediaPlayerFactory.unregisterIfActive(exo)) {
                val _ = runCatching { exo.stop() }
                val _ = runCatching { exo.clearMediaItems() }
                val _ = runCatching { exo.release() }
            }
        }
    }
    ThemedDialog(
        title = stringResource(R.string.world_sound_parcel_video_stream_title),
        subtitle = url,
        onDismissRequest = onDismiss,
        scrollableBody = false,
        maxWidth = 640.dp,
        modifier = Modifier.testTag("parcel_video_dialog"),
        confirmButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
            ) {
                Text(stringResource(R.string.world_sound_close_player))
            }
        },
    ) {
        errorMessage?.let { err ->
            Text(
                text = err,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier =
                Modifier
                    .padding(bottom = 8.dp)
                    .linkpointPoliteStatus(),
            )
        }
        AndroidView(
            factory = { context ->
                PlayerView(context).apply {
                    player = exo
                    useController = true
                }
            },
            update = { view ->
                if (view.player !== exo) {
                    view.player = exo
                }
            },
            modifier =
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f),
        )
    }
}

internal fun validatedExternalParcelMediaUrl(url: String): String? {
    val trimmed = url.trim()
    return if (StreamUrlResolver.isPlayableHttpUrl(trimmed)) trimmed else null
}

private fun isLikelyVideoUrl(
    url: String,
    mime: String,
): Boolean {
    val m = mime.lowercase()
    val u = url.lowercase()
    return m.startsWith("video/") ||
        u.endsWith(".mp4") || u.endsWith(".webm") || u.endsWith(".m3u8") || u.endsWith(".mov") || u.endsWith(".mkv")
}

@Composable
private fun statusText(
    s: StreamStatus,
    message: String?,
    enabled: Boolean,
) = when {
    !enabled -> stringResource(R.string.world_sound_stream_status_off_muted)
    s == StreamStatus.ERROR -> message ?: stringResource(R.string.world_sound_stream_status_could_not_play)
    s == StreamStatus.PREPARING -> message ?: stringResource(R.string.world_sound_stream_status_connecting)
    s == StreamStatus.PLAYING -> stringResource(R.string.world_sound_stream_status_playing)
    s == StreamStatus.PAUSED -> stringResource(R.string.world_sound_stream_status_paused)
    else -> stringResource(R.string.world_sound_stream_status_idle)
}

private data class NotificationCategoryRowSpec(
    val channel: BackgroundNotificationChannel,
    val titleRes: Int,
    val descRes: Int,
    val enabled: Boolean,
    val onEnabledChange: (Boolean) -> Unit,
)

private fun buildRingtonePickerIntent(
    ringtoneType: Int,
    pickerTitle: String,
    defaultUri: Uri?,
    storedTone: String?,
): Intent {
    val isSilent = Prefs.isSilentNotificationTone(storedTone)
    val existingUri: Uri? = when {
        isSilent -> null
        !storedTone.isNullOrBlank() -> runCatching { storedTone.toUri() }.getOrNull() ?: defaultUri
        else -> defaultUri
    }
    return Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
        putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, ringtoneType)
        putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
        putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
        putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, pickerTitle)
        if (defaultUri != null) {
            putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, defaultUri)
        }
        putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existingUri)
    }
}

private fun launchChannelSettingsAsync(
    scope: kotlinx.coroutines.CoroutineScope,
    context: Context,
    ensureChannelOnIo: () -> Unit,
    buildIntent: () -> Intent,
) {
    scope.launch {
        withContext(Dispatchers.IO) {
            ensureChannelOnIo()
        }
        val _ = runCatching {
            val intent = buildIntent()
            if (context !is Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}

/**
 * Unified five-channel Notification Alerts & Tones panel in [SoundScreen] providing per-category
 * toggles, system ringtone picker selection with versioned API 26+ channel rotation, isolated
 * on-demand tone preview, and direct Android OS channel settings shortcuts.
 */
@Composable
internal fun NotificationAlertsAndTonesPanel(host: ViewerHost) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val notifyPrivateIm by host.notifyPrivateIm.collectAsState()
    val notifyGroupChat by host.notifyGroupChat.collectAsState()
    val notifyInventoryOffers by host.notifyInventoryOffers.collectAsState()
    val notifyWorldAlerts by host.notifyWorldAlerts.collectAsState()
    val notifyLocalChat by host.notifyLocalChat.collectAsState()
    val notifyRadarAlerts by host.notifyRadarAlerts.collectAsState()
    val notifyMcpApprovals by host.notifyMcpApprovals.collectAsState()
    val notifyEventReminders by host.notifyEventReminders.collectAsState()
    val keywordAlertConfig by host.keywordAlertConfig.collectAsState()
    val notifyIncomingVoiceCalls by host.notifyIncomingVoiceCalls.collectAsState()
    val notifyMissedVoiceCalls by host.notifyMissedVoiceCalls.collectAsState()
    val notifyAppUpdates by host.notifyAppUpdates.collectAsState()
    val toneUris by host.notificationToneUris.collectAsState()
    val revisions by host.notificationChannelRevisions.collectAsState()
    val incomingVoiceCallRingtoneUri by host.incomingVoiceCallRingtoneUri.collectAsState()
    val incomingVoiceCallChannelRevision by host.incomingVoiceCallChannelRevision.collectAsState()
    val missedVoiceCallToneUri by host.missedVoiceCallToneUri.collectAsState()
    val missedVoiceCallChannelRevision by host.missedVoiceCallChannelRevision.collectAsState()
    val appUpdatesToneUri by host.appUpdatesToneUri.collectAsState()
    val appUpdatesChannelRevision by host.appUpdatesChannelRevision.collectAsState()

    val lifecycleOwner = LocalLifecycleOwner.current
    var pendingPickerChannelName by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingSpecialPickerKey by rememberSaveable { mutableStateOf<String?>(null) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                host.stopNotificationTonePreview()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            host.stopNotificationTonePreview()
        }
    }

    val ringtonePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val specialPickerKey = pendingSpecialPickerKey
        val channel = pendingPickerChannelName?.let { name ->
            BackgroundNotificationChannel.entries.firstOrNull { it.name == name }
        }
        pendingSpecialPickerKey = null
        pendingPickerChannelName = null
        if (result.resultCode == Activity.RESULT_OK) {
            val pickedUri = result.data?.let { data ->
                IntentCompat.getParcelableExtra(
                    data,
                    RingtoneManager.EXTRA_RINGTONE_PICKED_URI,
                    Uri::class.java,
                )
            }
            when (specialPickerKey) {
                Prefs.INCOMING_VOICE_CALL_TONE_CHANNEL_ID -> {
                    val mappedTone = mapPickedNotificationToneUri(
                        pickedUriString = pickedUri?.toString(),
                        defaultUriString = Settings.System.DEFAULT_RINGTONE_URI?.toString(),
                    )
                    host.setIncomingVoiceCallRingtone(mappedTone)
                }

                Prefs.MISSED_VOICE_CALL_TONE_CHANNEL_ID -> {
                    val mappedTone = mapPickedNotificationToneUri(
                        pickedUriString = pickedUri?.toString(),
                        defaultUriString = Settings.System.DEFAULT_NOTIFICATION_URI?.toString(),
                    )
                    host.setMissedVoiceCallTone(mappedTone)
                }

                Prefs.APP_UPDATES_TONE_CHANNEL_ID -> {
                    val mappedTone = mapPickedNotificationToneUri(
                        pickedUriString = pickedUri?.toString(),
                        defaultUriString = Settings.System.DEFAULT_NOTIFICATION_URI?.toString(),
                    )
                    host.setAppUpdatesTone(mappedTone)
                }

                else -> if (channel != null) {
                    val mappedTone = mapPickedNotificationToneUri(
                        pickedUriString = pickedUri?.toString(),
                        defaultUriString = Settings.System.DEFAULT_NOTIFICATION_URI?.toString(),
                    )
                    host.setNotificationTone(channel, mappedTone)
                }
            }
        }
    }

    fun launchChannelTonePicker(
        ringtoneType: Int,
        defaultUri: Uri?,
        storedTone: String?,
        pickerTitle: String,
        channelName: String? = null,
        specialKey: String? = null,
    ) {
        host.stopNotificationTonePreview()
        pendingPickerChannelName = channelName
        pendingSpecialPickerKey = specialKey
        val intent = buildRingtonePickerIntent(
            ringtoneType = ringtoneType,
            pickerTitle = pickerTitle,
            defaultUri = defaultUri,
            storedTone = storedTone,
        )
        val _ = ringtonePickerLauncher.safeLaunch(intent) {
            pendingPickerChannelName = null
            pendingSpecialPickerKey = null
        }
    }

    fun previewTone(channel: BackgroundNotificationChannel) {
        val _ = host.previewNotificationTone(channel)
    }

    fun previewIncomingVoiceCallRingtone() {
        val _ = host.previewIncomingVoiceCallRingtone()
    }

    fun previewMissedVoiceCallTone() {
        val _ = host.previewMissedVoiceCallTone()
    }

    fun previewAppUpdatesTone() {
        val _ = host.previewAppUpdatesTone()
    }

    fun openChannelSettings(channel: BackgroundNotificationChannel) {
        val activeRevision = (revisions[channel] ?: 1).coerceAtLeast(1)
        launchChannelSettingsAsync(
            scope = scope,
            context = ctx,
            ensureChannelOnIo = { host.backgroundNotifications.ensureChannelsRegistered() },
            buildIntent = {
                BackgroundNotificationManager.buildChannelSettingsIntent(
                    packageName = ctx.packageName,
                    channel = channel,
                    revision = (host.notificationChannelRevisions.value[channel] ?: activeRevision).coerceAtLeast(1),
                )
            },
        )
    }

    fun openIncomingVoiceCallChannelSettings() {
        val activeRevision = incomingVoiceCallChannelRevision
            .coerceAtLeast(app.linkpoint.viewer.voice.VoiceCallNotifications.DEFAULT_INCOMING_CALL_CHANNEL_REVISION)
        val toneUri = incomingVoiceCallRingtoneUri
        launchChannelSettingsAsync(
            scope = scope,
            context = ctx,
            ensureChannelOnIo = {
                val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
                if (nm != null) {
                    app.linkpoint.viewer.voice.VoiceCallNotifications.ensureChannels(
                        context = ctx,
                        nm = nm,
                        incomingRevision = activeRevision,
                        incomingToneUri = toneUri,
                    )
                }
            },
            buildIntent = {
                app.linkpoint.viewer.voice.VoiceCallNotifications.buildIncomingChannelSettingsIntent(
                    packageName = ctx.packageName,
                    revision = host.incomingVoiceCallChannelRevision.value,
                )
            },
        )
    }

    fun openMissedVoiceCallChannelSettings() {
        val activeRevision = missedVoiceCallChannelRevision
            .coerceAtLeast(app.linkpoint.viewer.voice.VoiceCallNotifications.DEFAULT_MISSED_CALL_CHANNEL_REVISION)
        val toneUri = missedVoiceCallToneUri
        launchChannelSettingsAsync(
            scope = scope,
            context = ctx,
            ensureChannelOnIo = {
                val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
                if (nm != null) {
                    app.linkpoint.viewer.voice.VoiceCallNotifications.ensureChannels(
                        context = ctx,
                        nm = nm,
                        missedRevision = activeRevision,
                        missedToneUri = toneUri,
                    )
                }
            },
            buildIntent = {
                app.linkpoint.viewer.voice.VoiceCallNotifications.buildMissedChannelSettingsIntent(
                    packageName = ctx.packageName,
                    revision = host.missedVoiceCallChannelRevision.value,
                )
            },
        )
    }

    fun openAppUpdatesChannelSettings() {
        val activeRevision = appUpdatesChannelRevision
            .coerceAtLeast(app.linkpoint.viewer.update.UpdateNotifications.DEFAULT_CHANNEL_REVISION)
        val toneUri = appUpdatesToneUri
        launchChannelSettingsAsync(
            scope = scope,
            context = ctx,
            ensureChannelOnIo = {
                app.linkpoint.viewer.update.UpdateNotifications.ensureChannel(
                    context = ctx,
                    revision = activeRevision,
                    toneUri = toneUri,
                )
            },
            buildIntent = {
                app.linkpoint.viewer.update.UpdateNotifications.buildChannelSettingsIntent(
                    packageName = ctx.packageName,
                    revision = host.appUpdatesChannelRevision.value,
                )
            },
        )
    }

    val defaultToneLabel = stringResource(R.string.sound_notif_tone_default)
    val silentToneLabel = stringResource(R.string.sound_notif_tone_silent)
    val categories = listOf(
        NotificationCategoryRowSpec(
            channel = BackgroundNotificationChannel.PRIVATE_IM,
            titleRes = R.string.sound_notif_channel_private_im_title,
            descRes = R.string.sound_notif_channel_private_im_desc,
            enabled = notifyPrivateIm,
            onEnabledChange = host::setNotifyPrivateIm,
        ),
        NotificationCategoryRowSpec(
            channel = BackgroundNotificationChannel.GROUP_CHAT,
            titleRes = R.string.sound_notif_channel_group_chat_title,
            descRes = R.string.sound_notif_channel_group_chat_desc,
            enabled = notifyGroupChat,
            onEnabledChange = host::setNotifyGroupChat,
        ),
        NotificationCategoryRowSpec(
            channel = BackgroundNotificationChannel.INVENTORY_OFFERS,
            titleRes = R.string.sound_notif_channel_inventory_offers_title,
            descRes = R.string.sound_notif_channel_inventory_offers_desc,
            enabled = notifyInventoryOffers,
            onEnabledChange = host::setNotifyInventoryOffers,
        ),
        NotificationCategoryRowSpec(
            channel = BackgroundNotificationChannel.WORLD_ALERTS,
            titleRes = R.string.sound_notif_channel_world_alerts_title,
            descRes = R.string.sound_notif_channel_world_alerts_desc,
            enabled = notifyWorldAlerts,
            onEnabledChange = host::setNotifyWorldAlerts,
        ),
        NotificationCategoryRowSpec(
            channel = BackgroundNotificationChannel.LOCAL_CHAT,
            titleRes = R.string.sound_notif_channel_local_chat_title,
            descRes = R.string.sound_notif_channel_local_chat_desc,
            enabled = notifyLocalChat,
            onEnabledChange = host::setNotifyLocalChat,
        ),
        NotificationCategoryRowSpec(
            channel = BackgroundNotificationChannel.RADAR_ALERTS,
            titleRes = R.string.sound_notif_channel_radar_alerts_title,
            descRes = R.string.sound_notif_channel_radar_alerts_desc,
            enabled = notifyRadarAlerts,
            onEnabledChange = host::setNotifyRadarAlerts,
        ),
        NotificationCategoryRowSpec(
            channel = BackgroundNotificationChannel.KEYWORD_ALERTS,
            titleRes = R.string.sound_notif_channel_keyword_alerts_title,
            descRes = R.string.sound_notif_channel_keyword_alerts_desc,
            enabled = keywordAlertConfig.enabled,
            onEnabledChange = host::setKeywordAlertsEnabled,
        ),
        NotificationCategoryRowSpec(
            channel = BackgroundNotificationChannel.MCP_APPROVALS,
            titleRes = R.string.sound_notif_channel_mcp_approvals_title,
            descRes = R.string.sound_notif_channel_mcp_approvals_desc,
            enabled = notifyMcpApprovals,
            onEnabledChange = host::setNotifyMcpApprovals,
        ),
        NotificationCategoryRowSpec(
            channel = BackgroundNotificationChannel.EVENT_REMINDERS,
            titleRes = R.string.notif_channel_event_reminders_name,
            descRes = R.string.notif_channel_event_reminders_desc,
            enabled = notifyEventReminders,
            onEnabledChange = host::setNotifyEventReminders,
        ),
    )

    ThemedToolPanel(
        title = stringResource(R.string.sound_notif_panel_title),
        subtitle = stringResource(R.string.sound_notif_panel_subtitle),
        modifier = Modifier.testTag(SOUND_NOTIFICATIONS_PANEL_KEY),
    ) {
        categories.forEachIndexed { index, spec ->
            if (index > 0) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            val storedUri = toneUris[spec.channel]
            NotificationToneChannelRow(
                channelId = spec.channel.channelId,
                title = stringResource(spec.titleRes),
                description = stringResource(spec.descRes),
                enabled = spec.enabled,
                toneUri = storedUri,
                defaultToneLabel = defaultToneLabel,
                silentToneLabel = silentToneLabel,
                onEnabledChange = spec.onEnabledChange,
                onChooseTone = { pickerTitle ->
                    launchChannelTonePicker(
                        ringtoneType = RingtoneManager.TYPE_NOTIFICATION,
                        defaultUri = Settings.System.DEFAULT_NOTIFICATION_URI,
                        storedTone = storedUri,
                        pickerTitle = pickerTitle,
                        channelName = spec.channel.name,
                    )
                },
                onPreviewTone = { previewTone(spec.channel) },
                onOpenChannelSettings = { openChannelSettings(spec.channel) },
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        NotificationToneChannelRow(
            channelId = Prefs.INCOMING_VOICE_CALL_TONE_CHANNEL_ID,
            title = stringResource(R.string.sound_notif_channel_voice_incoming_call_title),
            description = stringResource(R.string.sound_notif_channel_voice_incoming_call_desc),
            enabled = notifyIncomingVoiceCalls,
            toneUri = incomingVoiceCallRingtoneUri,
            defaultToneLabel = defaultToneLabel,
            silentToneLabel = silentToneLabel,
            onEnabledChange = host::setNotifyIncomingVoiceCalls,
            onChooseTone = { pickerTitle ->
                launchChannelTonePicker(
                    ringtoneType = RingtoneManager.TYPE_RINGTONE,
                    defaultUri = Settings.System.DEFAULT_RINGTONE_URI,
                    storedTone = incomingVoiceCallRingtoneUri,
                    pickerTitle = pickerTitle,
                    specialKey = Prefs.INCOMING_VOICE_CALL_TONE_CHANNEL_ID,
                )
            },
            onPreviewTone = ::previewIncomingVoiceCallRingtone,
            onOpenChannelSettings = ::openIncomingVoiceCallChannelSettings,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        NotificationToneChannelRow(
            channelId = Prefs.MISSED_VOICE_CALL_TONE_CHANNEL_ID,
            title = stringResource(R.string.sound_notif_channel_voice_missed_call_title),
            description = stringResource(R.string.sound_notif_channel_voice_missed_call_desc),
            enabled = notifyMissedVoiceCalls,
            toneUri = missedVoiceCallToneUri,
            defaultToneLabel = defaultToneLabel,
            silentToneLabel = silentToneLabel,
            onEnabledChange = host::setNotifyMissedVoiceCalls,
            onChooseTone = { pickerTitle ->
                launchChannelTonePicker(
                    ringtoneType = RingtoneManager.TYPE_NOTIFICATION,
                    defaultUri = Settings.System.DEFAULT_NOTIFICATION_URI,
                    storedTone = missedVoiceCallToneUri,
                    pickerTitle = pickerTitle,
                    specialKey = Prefs.MISSED_VOICE_CALL_TONE_CHANNEL_ID,
                )
            },
            onPreviewTone = ::previewMissedVoiceCallTone,
            onOpenChannelSettings = ::openMissedVoiceCallChannelSettings,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        NotificationToneChannelRow(
            channelId = Prefs.APP_UPDATES_TONE_CHANNEL_ID,
            title = stringResource(R.string.sound_notif_channel_app_updates_title),
            description = stringResource(R.string.sound_notif_channel_app_updates_desc),
            enabled = notifyAppUpdates,
            toneUri = appUpdatesToneUri,
            defaultToneLabel = defaultToneLabel,
            silentToneLabel = silentToneLabel,
            onEnabledChange = host::setNotifyAppUpdates,
            onChooseTone = { pickerTitle ->
                launchChannelTonePicker(
                    ringtoneType = RingtoneManager.TYPE_NOTIFICATION,
                    defaultUri = Settings.System.DEFAULT_NOTIFICATION_URI,
                    storedTone = appUpdatesToneUri,
                    pickerTitle = pickerTitle,
                    specialKey = Prefs.APP_UPDATES_TONE_CHANNEL_ID,
                )
            },
            onPreviewTone = ::previewAppUpdatesTone,
            onOpenChannelSettings = ::openAppUpdatesChannelSettings,
        )
    }
}

@Composable
private fun NotificationToneChannelRow(
    channelId: String,
    title: String,
    description: String,
    enabled: Boolean,
    toneUri: String?,
    defaultToneLabel: String,
    silentToneLabel: String,
    onEnabledChange: (Boolean) -> Unit,
    onChooseTone: (pickerTitle: String) -> Unit,
    onPreviewTone: () -> Unit,
    onOpenChannelSettings: () -> Unit,
) {
    val ctx = LocalContext.current
    val isSilent = Prefs.isSilentNotificationTone(toneUri)
    val resolvedToneTitle = rememberResolvedNotificationToneTitle(
        context = ctx,
        toneUri = toneUri,
        defaultLabel = defaultToneLabel,
        silentLabel = silentToneLabel,
    )
    val pickerTitle = stringResource(R.string.sound_notif_picker_title, title)
    val previewCd = stringResource(R.string.sound_notif_preview_cd, title)
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ThemedSwitchRow(
            title = title,
            summary = stringResource(
                R.string.sound_notif_channel_summary_with_tone,
                description,
                resolvedToneTitle,
            ),
            checked = enabled,
            onCheckedChange = onEnabledChange,
            modifier = Modifier.testTag("sound_notif_${channelId}_switch"),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ThemedButton(
                onClick = { onChooseTone(pickerTitle) },
                enabled = enabled,
                variant = ThemedButtonVariant.OUTLINED,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.testTag("sound_notif_${channelId}_choose_tone"),
            ) {
                Text(
                    text = stringResource(R.string.sound_notif_choose_tone),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ThemedButton(
                onClick = onPreviewTone,
                enabled = enabled && !isSilent,
                variant = ThemedButtonVariant.OUTLINED,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                playInteractionSound = false,
                modifier = Modifier.testTag("sound_notif_${channelId}_preview"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = previewCd,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.sound_notif_preview),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.weight(1f))
            ThemedButton(
                onClick = onOpenChannelSettings,
                enabled = enabled,
                variant = ThemedButtonVariant.TEXT,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                modifier = Modifier.testTag("sound_notif_${channelId}_os_settings"),
            ) {
                Text(
                    text = stringResource(R.string.sound_notif_os_settings),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

internal fun mapPickedNotificationToneUri(
    pickedUriString: String?,
    defaultUriString: String?,
): String? {
    val cleanPicked = pickedUriString?.trim()?.takeIf { it.isNotEmpty() }
        ?: return Prefs.NOTIFICATION_TONE_SILENT
    val cleanDefault = defaultUriString?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanDefault != null && cleanPicked == cleanDefault) {
        return null
    }
    return Prefs.normalizeNotificationToneUri(cleanPicked)
}

@Composable
internal fun rememberResolvedNotificationToneTitle(
    context: android.content.Context,
    toneUri: String?,
    defaultLabel: String,
    silentLabel: String,
    ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.IO,
    titleResolver: (android.content.Context, String?, String, String) -> String = ::resolveNotificationToneTitle,
): String {
    val fallbackLabel = remember(toneUri, defaultLabel, silentLabel) {
        if (Prefs.isSilentNotificationTone(toneUri)) silentLabel else defaultLabel
    }
    val needsAsyncLookup = remember(toneUri) {
        !Prefs.isSilentNotificationTone(toneUri) && !toneUri.isNullOrBlank()
    }
    val appContext = remember(context) { context.applicationContext ?: context }
    val resolved by produceState(
        initialValue = fallbackLabel,
        keys = arrayOf(appContext, toneUri, defaultLabel, silentLabel),
    ) {
        value = fallbackLabel
        if (needsAsyncLookup) {
            value = kotlinx.coroutines.withContext(ioDispatcher) {
                titleResolver(appContext, toneUri, defaultLabel, silentLabel)
            }
        }
    }
    return if (!needsAsyncLookup) fallbackLabel else resolved
}

internal fun resolveNotificationToneTitle(
    context: android.content.Context,
    toneUri: String?,
    defaultLabel: String,
    silentLabel: String,
): String {
    if (Prefs.isSilentNotificationTone(toneUri)) return silentLabel
    val parsed = toneUri?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
        runCatching { raw.toUri() }.getOrNull()
    } ?: return defaultLabel
    return runCatching {
        RingtoneManager.getRingtone(context, parsed)
            ?.getTitle(context)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }.getOrNull() ?: defaultLabel
}

internal fun formatSoundExplorerTime(
    timestampMs: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String = if (timestampMs <= 0L) {
    "—"
} else {
    runCatching {
        LocaleFormatters.formatLocalizedTime(
            timestampMs = timestampMs,
            zoneId = zoneId,
            locale = locale,
        )
    }.getOrDefault("—")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SoundExplorerSection(
    entries: List<SoundHistoryEntry>,
    activeChannelCount: Int,
    logPaused: Boolean,
    previewingSoundId: UUID?,
    blacklistedSoundIds: Set<UUID>,
    permanentBlacklistedSoundIds: Set<UUID>,
    selfAvatarId: UUID?,
    onTogglePauseLog: (Boolean) -> Unit,
    onStopAllSounds: () -> Unit,
    onPlayLocally: (UUID) -> Unit,
    onStopLocally: () -> Unit,
    onLookAt: (SoundHistoryEntry) -> Unit,
    onStopSound: (UUID) -> Unit,
    onBlacklistTemporary: (SoundHistoryEntry) -> Unit,
    onBlacklistPermanent: (SoundHistoryEntry) -> Unit,
    onMuteSource: (SoundHistoryEntry) -> Unit,
    onCopySoundUuid: (UUID) -> Unit,
) {
    var sourceFilter by rememberSaveable { mutableStateOf(SoundExplorerFilter.ALL) }
    var deduplicateRepeated by rememberSaveable { mutableStateOf(false) }
    var expandedEntryId by rememberSaveable { mutableStateOf<Long?>(null) }

    val displayedEntries = remember(entries, sourceFilter, deduplicateRepeated) {
        filterSoundHistory(
            entries = entries,
            filter = sourceFilter,
            deduplicateRepeatedAssets = deduplicateRepeated,
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("sound_explorer_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.world_sound_explorer_title),
                style = MaterialTheme.typography.labelLarge,
            )
            Text(
                text = pluralStringResource(
                    R.plurals.world_sound_explorer_summary,
                    activeChannelCount,
                    activeChannelCount,
                    entries.size,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("sound_explorer_summary"),
            )
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedChip(
                selected = logPaused,
                onClick = { onTogglePauseLog(!logPaused) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Pause,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = { Text(stringResource(R.string.world_sound_explorer_pause_log)) },
                modifier = Modifier.testTag("sound_explorer_pause_log"),
            )
            ThemedButton(
                onClick = onStopAllSounds,
                enabled = activeChannelCount > 0,
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("sound_explorer_stop_all"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Stop,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.world_sound_explorer_stop_all))
            }
        }

        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ThemedChip(
                selected = sourceFilter == SoundExplorerFilter.ALL,
                onClick = { sourceFilter = SoundExplorerFilter.ALL },
                label = { Text(stringResource(R.string.world_sound_explorer_filter_all)) },
                modifier = Modifier.testTag("sound_explorer_filter_all"),
            )
            ThemedChip(
                selected = sourceFilter == SoundExplorerFilter.AVATARS,
                onClick = { sourceFilter = SoundExplorerFilter.AVATARS },
                label = { Text(stringResource(R.string.world_sound_explorer_filter_avatars)) },
                modifier = Modifier.testTag("sound_explorer_filter_avatars"),
            )
            ThemedChip(
                selected = sourceFilter == SoundExplorerFilter.OBJECTS,
                onClick = { sourceFilter = SoundExplorerFilter.OBJECTS },
                label = { Text(stringResource(R.string.world_sound_explorer_filter_objects)) },
                modifier = Modifier.testTag("sound_explorer_filter_objects"),
            )
            ThemedChip(
                selected = deduplicateRepeated,
                onClick = { deduplicateRepeated = !deduplicateRepeated },
                label = { Text(stringResource(R.string.world_sound_explorer_repeated_asset)) },
                modifier = Modifier.testTag("sound_explorer_deduplicate"),
            )
        }

        if (displayedEntries.isEmpty()) {
            Text(
                text = stringResource(
                    if (entries.isEmpty()) {
                        R.string.world_sound_explorer_empty
                    } else {
                        R.string.world_sound_explorer_empty_filtered
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("sound_explorer_empty"),
            )
        } else {
            val expandedStateLabel = stringResource(R.string.world_action_accordion_expanded)
            val collapsedStateLabel = stringResource(R.string.world_action_accordion_collapsed)
            val expandDetailsLabel = stringResource(R.string.world_sound_explorer_expand_details)
            val collapseDetailsLabel = stringResource(R.string.world_sound_explorer_collapse_details)
            for (entry in displayedEntries) {
                val isExpanded = expandedEntryId == entry.id
                val isPreviewing = previewingSoundId == entry.soundId
                val isBlacklisted = entry.soundId in blacklistedSoundIds
                val isPermanentBlacklisted = entry.soundId in permanentBlacklistedSoundIds
                val isValidBlacklistTarget = AssetBlacklistStore.isValidTarget(entry.soundId, selfAvatarId)
                val categoryLabel = stringResource(
                    if (entry.sourceCategory == SoundSourceCategory.AVATAR) {
                        R.string.world_sound_explorer_category_avatar
                    } else {
                        R.string.world_sound_explorer_category_object
                    },
                )
                val statusLabel = stringResource(
                    if (entry.active) {
                        R.string.world_sound_explorer_status_active
                    } else {
                        R.string.world_sound_explorer_status_finished
                    },
                )
                val playbackTypeLabel = stringResource(
                    if (entry.looping) {
                        R.string.world_sound_explorer_looping
                    } else {
                        R.string.world_sound_explorer_one_shot
                    },
                )
                val blacklistedLabel = stringResource(R.string.world_sound_explorer_blacklisted)
                val timeLabel = formatSoundExplorerTime(entry.timestampMs)
                val distanceLabel = stringResource(
                    R.string.world_unit_meters_format,
                    LocaleFormatters.formatDecimal(entry.distanceMeters, decimals = 1),
                )
                val metadataLine = buildString {
                    append(categoryLabel)
                    append(" · ")
                    append(statusLabel)
                    append(" · ")
                    append(playbackTypeLabel)
                    append(" · ")
                    append(distanceLabel)
                    append(" · ")
                    append(timeLabel)
                    if (isBlacklisted) {
                        append(" · ")
                        append(blacklistedLabel)
                    }
                }

                Surface(
                    color = if (isExpanded) {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .audioClickable(
                                    role = Role.Button,
                                    onClickLabel = if (isExpanded) collapseDetailsLabel else expandDetailsLabel,
                                    sound = UiInteractionSound.SELECTION_TICK,
                                ) {
                                    expandedEntryId = if (isExpanded) null else entry.id
                                }
                                .semantics(mergeDescendants = true) {
                                    stateDescription = if (isExpanded) expandedStateLabel else collapsedStateLabel
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                                .testTag("sound_explorer_row_${entry.id}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.GraphicEq,
                                contentDescription = null,
                                tint = if (entry.active) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = entry.label,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = if (entry.active) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = metadataLine,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isBlacklisted) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            ThemedIconButton(
                                onClick = {
                                    if (isPreviewing) {
                                        onStopLocally()
                                    } else {
                                        onPlayLocally(entry.soundId)
                                    }
                                },
                                modifier = Modifier
                                    .defaultMinSize(48.dp, 48.dp)
                                    .testTag("sound_explorer_quick_preview_${entry.id}"),
                                playInteractionSound = false,
                            ) {
                                Icon(
                                    imageVector = if (isPreviewing) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                                    contentDescription = stringResource(
                                        if (isPreviewing) {
                                            R.string.world_sound_explorer_stop_locally
                                        } else {
                                            R.string.world_sound_explorer_play_locally
                                        },
                                    ),
                                )
                            }
                        }

                        if (isExpanded) {
                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 8.dp, end = 8.dp, bottom = 8.dp)
                                    .testTag("sound_explorer_actions_${entry.id}"),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                ThemedButton(
                                    onClick = {
                                        if (isPreviewing) {
                                            onStopLocally()
                                        } else {
                                            onPlayLocally(entry.soundId)
                                        }
                                    },
                                    checked = isPreviewing,
                                    variant = if (isPreviewing) {
                                        ThemedButtonVariant.PRIMARY
                                    } else {
                                        ThemedButtonVariant.OUTLINED
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag(
                                            if (isPreviewing) {
                                                "sound_explorer_stop_local_${entry.id}"
                                            } else {
                                                "sound_explorer_play_local_${entry.id}"
                                            },
                                        ),
                                    playInteractionSound = false,
                                ) {
                                    Icon(
                                        imageVector = if (isPreviewing) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        stringResource(
                                            if (isPreviewing) {
                                                R.string.world_sound_explorer_stop_locally
                                            } else {
                                                R.string.world_sound_explorer_play_locally
                                            },
                                        ),
                                    )
                                }

                                ThemedButton(
                                    onClick = { onLookAt(entry) },
                                    variant = ThemedButtonVariant.OUTLINED,
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("sound_explorer_look_at_${entry.id}"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.CenterFocusStrong,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.world_sound_explorer_look_at))
                                }

                                ThemedButton(
                                    onClick = { onStopSound(entry.soundId) },
                                    enabled = entry.active,
                                    variant = ThemedButtonVariant.OUTLINED,
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("sound_explorer_stop_${entry.id}"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Stop,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.world_sound_explorer_stop))
                                }

                                ThemedButton(
                                    onClick = { onBlacklistTemporary(entry) },
                                    enabled = isValidBlacklistTarget && !isBlacklisted,
                                    variant = ThemedButtonVariant.OUTLINED,
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("sound_explorer_blacklist_temp_${entry.id}"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Block,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.world_sound_explorer_blacklist_temp))
                                }

                                ThemedButton(
                                    onClick = { onBlacklistPermanent(entry) },
                                    enabled = isValidBlacklistTarget && !isPermanentBlacklisted,
                                    variant = ThemedButtonVariant.OUTLINED,
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("sound_explorer_blacklist_perm_${entry.id}"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Block,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.world_sound_explorer_blacklist_perm))
                                }

                                val muteTarget = entry.objectId ?: entry.ownerId
                                if (muteTarget != null) {
                                    ThemedButton(
                                        onClick = { onMuteSource(entry) },
                                        variant = ThemedButtonVariant.OUTLINED,
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("sound_explorer_mute_source_${entry.id}"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.VolumeOff,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.world_sound_explorer_mute_source))
                                    }
                                }

                                ThemedButton(
                                    onClick = { onCopySoundUuid(entry.soundId) },
                                    variant = ThemedButtonVariant.OUTLINED,
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("sound_explorer_copy_uuid_${entry.id}"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.ContentCopy,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.world_sound_explorer_copy_uuid))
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
private fun AudioStreamingCachePanel(
    host: ViewerHost,
    onRequestClearBucket: (CacheBucket) -> Unit,
) {
    val overview by host.cacheOverview.collectAsState()
    val soundStats = overview.buckets.firstOrNull { it.bucket == CacheBucket.SOUNDS }
    val streamStats = overview.buckets.firstOrNull { it.bucket == CacheBucket.STREAMING }
    LaunchedEffect(Unit) { host.refreshCacheOverview() }
    ThemedToolPanel(
        title = stringResource(R.string.world_sound_disk_caches_panel_title),
        subtitle = stringResource(
            R.string.world_sound_disk_caches_panel_subtitle,
            AssetCacheManager.formatBytes(overview.totalLimitBytes),
        ),
    ) {
        Text(
            stringResource(
                R.string.world_sound_local_sounds,
                AssetCacheManager.formatBytes(soundStats?.bytesUsed ?: 0L),
                AssetCacheManager.formatBytes(soundStats?.limitBytes ?: 0L),
            ),
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            stringResource(
                R.string.world_sound_streaming_media,
                AssetCacheManager.formatBytes(streamStats?.bytesUsed ?: 0L),
                AssetCacheManager.formatBytes(streamStats?.limitBytes ?: 0L),
            ),
            style = MaterialTheme.typography.bodySmall,
        )
        ThemedFlowActionRow {
            ThemedButton(
                onClick = { onRequestClearBucket(CacheBucket.SOUNDS) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("sound_clear_sounds_cache"),
                variant = ThemedButtonVariant.OUTLINED,
            ) { Text(stringResource(R.string.world_sound_clear_sounds)) }
            ThemedButton(
                onClick = { onRequestClearBucket(CacheBucket.STREAMING) },
                modifier =
                Modifier
                    .defaultMinSize(
                        minHeight = 48.dp,
                    ).testTag("sound_clear_streaming_cache"),
                variant = ThemedButtonVariant.OUTLINED,
            ) { Text(stringResource(R.string.world_sound_clear_streams)) }
        }
    }
}

@Composable
private fun SpokenReadoutPanel(host: ViewerHost) {
    val cfg by host.audioSettings.collectAsState()
    val spokenReadoutState by host.spokenReadout.state.collectAsState()
    val readoutSubtitle = when {
        !cfg.spokenReadoutEnabled -> stringResource(R.string.sound_spoken_readout_subtitle_off)

        spokenReadoutState.isMuted -> stringResource(R.string.sound_spoken_readout_subtitle_muted)

        else -> stringResource(
            R.string.sound_spoken_readout_subtitle_active,
            (cfg.spokenReadoutVolume * 100).roundToInt(),
        )
    }
    ThemedToolPanel(
        title = stringResource(R.string.sound_spoken_readout_panel_title),
        subtitle = readoutSubtitle,
        accentColor = MaterialTheme.colorScheme.tertiary,
    ) {
        ThemedSwitchRow(
            title = stringResource(R.string.sound_spoken_readout_enable_title),
            summary = stringResource(R.string.sound_spoken_readout_enable_summary),
            checked = cfg.spokenReadoutEnabled,
            onCheckedChange = { enabled -> host.setAudio { it.copy(spokenReadoutEnabled = enabled) } },
            modifier = Modifier.testTag("sound_spoken_readout_switch"),
        )
        if (spokenReadoutState.engineStatus == SpokenReadoutEngineStatus.UNAVAILABLE) {
            ThemedInlineStatusBanner(
                message = stringResource(R.string.sound_spoken_readout_tts_unavailable_notice),
                tone = StatusBadgeTone.WARNING,
                icon = Icons.Filled.Info,
                liveRegionMode = LiveRegionMode.Polite,
                modifier = Modifier.testTag("sound_spoken_readout_tts_unavailable_banner"),
            )
        } else if (spokenReadoutState.engineStatus == SpokenReadoutEngineStatus.LANGUAGE_MISSING ||
            spokenReadoutState.lastMissingLocaleTag != null
        ) {
            val missingTag = spokenReadoutState.lastMissingLocaleTag
                ?: Locale.getDefault().toLanguageTag()
            ThemedInlineStatusBanner(
                message = stringResource(R.string.sound_spoken_readout_tts_language_missing_notice, missingTag),
                tone = StatusBadgeTone.WARNING,
                icon = Icons.Filled.Info,
                liveRegionMode = LiveRegionMode.Polite,
                modifier = Modifier.testTag("sound_spoken_readout_tts_language_missing_banner"),
            )
        }
        ThemedLabeledSlider(
            label = stringResource(R.string.sound_spoken_readout_volume_label),
            value = cfg.spokenReadoutVolume,
            onValueChange = { v -> host.setAudio { it.copy(spokenReadoutVolume = v) } },
            enabled = cfg.effectiveSpokenReadoutOn,
            unit = SliderValueUnit.PERCENT,
            sliderModifier = Modifier.testTag("sound_spoken_readout_volume_slider"),
        )
        ThemedLabeledSlider(
            label = stringResource(R.string.sound_spoken_readout_rate_label),
            value = cfg.spokenReadoutRate,
            onValueChange = { v -> host.setAudio { it.copy(spokenReadoutRate = v) } },
            valueRange = 0.5f..2.0f,
            enabled = cfg.effectiveSpokenReadoutOn,
            valueFormatter = { v -> String.format(Locale.getDefault(), "%.2fx", v) },
            sliderModifier = Modifier.testTag("sound_spoken_readout_rate_slider"),
        )
        ThemedSwitchRow(
            title = stringResource(R.string.sound_spoken_readout_headset_only_title),
            summary = stringResource(R.string.sound_spoken_readout_headset_only_summary),
            checked = cfg.spokenReadoutHeadsetOnly,
            enabled = cfg.spokenReadoutEnabled,
            onCheckedChange = { headsetOnly -> host.setAudio { it.copy(spokenReadoutHeadsetOnly = headsetOnly) } },
            modifier = Modifier.testTag("sound_spoken_readout_headset_only"),
        )
        ThemedSectionTitle(stringResource(R.string.sound_spoken_readout_channels_title))
        ThemedFlowActionRow(horizontalSpacing = 6.dp) {
            val channels = listOf(
                Triple(SpokenReadoutChannel.LOCAL_CHAT, R.string.sound_spoken_readout_channel_local_chat, "local_chat"),
                Triple(SpokenReadoutChannel.PRIVATE_IM, R.string.sound_spoken_readout_channel_private_im, "private_im"),
                Triple(SpokenReadoutChannel.GROUP_CHAT, R.string.sound_spoken_readout_channel_group_chat, "group_chat"),
                Triple(SpokenReadoutChannel.RADAR_ALERTS, R.string.sound_spoken_readout_channel_radar_alerts, "radar_alerts"),
                Triple(SpokenReadoutChannel.SCRIPT_DIALOGS, R.string.sound_spoken_readout_channel_script_dialogs, "script_dialogs"),
            )
            for ((channel, labelRes, tagSuffix) in channels) {
                val selected = cfg.isSpokenReadoutChannelEnabled(channel)
                ThemedChip(
                    selected = selected && cfg.spokenReadoutEnabled,
                    enabled = cfg.spokenReadoutEnabled,
                    onClick = {
                        host.setAudio { it.withSpokenReadoutChannelEnabled(channel, !selected) }
                    },
                    label = { Text(stringResource(labelRes)) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("sound_spoken_readout_channel_$tagSuffix"),
                )
            }
        }
        if (cfg.spokenReadoutEnabled) {
            ThemedFlowActionRow(horizontalSpacing = 6.dp) {
                ThemedHudChip(
                    label = stringResource(R.string.sound_spoken_readout_skip_chip),
                    onClick = { host.spokenReadout.skipCurrent() },
                    enabled = spokenReadoutState.isSpeaking || spokenReadoutState.queueDepth > 0,
                    modifier = Modifier.testTag("sound_spoken_readout_skip"),
                )
                ThemedHudChip(
                    label = stringResource(
                        if (spokenReadoutState.isMuted) {
                            R.string.sound_spoken_readout_unmute_chip
                        } else {
                            R.string.sound_spoken_readout_mute_chip
                        },
                    ),
                    onClick = {
                        val _ = host.spokenReadout.toggleMuted()
                    },
                    modifier = Modifier.testTag("sound_spoken_readout_mute"),
                )
            }
        }
    }
}
