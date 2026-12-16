package app.linkpoint.viewer.ui

import android.app.Activity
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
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
import app.linkpoint.core.audio.StreamUrlResolver
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.model.MediaState
import app.linkpoint.viewer.BackgroundNotificationChannel
import app.linkpoint.viewer.BackgroundNotificationManager
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.audio.StreamStatus
import app.linkpoint.viewer.audio.UiSoundCategory
import app.linkpoint.viewer.audio.UiSoundEffect
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.media.MediaPlayerRole
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LinkpointUiAudio
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.StatusBadgeTone
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedEntityIconButton
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedInlineStatusBanner
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.rememberUiAudioPerformer
import app.linkpoint.viewer.ui.components.resolveUiAudioProfile
import kotlin.math.roundToInt

internal const val SOUND_NOTIFICATIONS_PANEL_KEY = "sound_notifications_panel"

/**
 * Full Second Life-grade Audio, Streaming, Media & Local Sounds mixer styled natively for all
 * 6 Linkpoint Layout Packs via [ThemedToolPanel].
 */
@Composable
fun SoundScreen(host: ViewerHost) {
    val cfg by host.audioSettings.collectAsState()
    val playing by host.soundController.playing.collectAsState()
    val activeSources by host.soundController.activeSources.collectAsState()
    val spatialStatus by host.soundController.spatializerStatus.collectAsState()
    val audio by host.parcelAudio.state.collectAsState()
    val parcel by host.session.parcel.collectAsState()
    val playback by host.session.mediaPlayback.collectAsState()
    val notificationToneUris by host.notificationToneUris.collectAsState()
    val ctx = LocalContext.current
    val performUiAudio = rememberUiAudioPerformer()

    var customUrlDraft by remember(audio.customMusicUrl) { mutableStateOf(audio.customMusicUrl) }
    var videoPlayerUrl by remember { mutableStateOf<String?>(null) }
    var pendingClearBucket by remember { mutableStateOf<CacheBucket?>(null) }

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
        LazyColumn(
            state = soundListState,
            modifier =
            Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .testTag("sound_mixer_list"),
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
                val parcelMusic = parcel?.musicUrl?.takeIf { it.isNotBlank() }
                val activeUrl = audio.activeMusicUrl
                val meta = audio.musicMeta
                ThemedToolPanel(
                    title = "Parcel Music & Live Radio",
                    subtitle = buildString {
                        append(statusText(audio.music, audio.musicMessage, cfg.effectiveMusicOn))
                        meta.bitrateKbps?.let { append(" · $it kbps") }
                    },
                    accentColor = MaterialTheme.colorScheme.secondary,
                ) {
                    val musicStatusLabel = statusText(audio.music, audio.musicMessage, cfg.effectiveMusicOn)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThemedSwitchRow(
                            title = "Music stream",
                            summary = "Media3 engine · SHOUTcast, Icecast, MP3, AAC+, Ogg, HLS & .pls/.m3u",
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
                                Icon(Icons.Filled.Refresh, contentDescription = "Reconnect stream")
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
                        label = "Music stream volume",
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
                        if (audio.music ==
                            StreamStatus.ERROR
                        ) {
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
                    Text(
                        text =
                        when {
                            audio.customMusicUrl.isNotBlank() -> {
                                "Custom override: ${audio.customMusicUrl}"
                            }

                            parcelMusic != null -> {
                                "Parcel stream: $parcelMusic"
                            }

                            else -> {
                                "This parcel has no music stream URL. " +
                                    "Enter a custom stream below to listen anytime."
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
                        onValueChange = { customUrlDraft = it },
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
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemedButton(
                            enabled =
                            customUrlDraft.isNotBlank() &&
                                StreamUrlResolver.isPlayableHttpUrl(
                                    customUrlDraft,
                                ),
                            onClick = { host.parcelAudio.setCustomMusicUrl(customUrlDraft) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("sound_custom_stream_play"),
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.world_sound_play_stream))
                        }
                        if (audio.customMusicUrl.isNotBlank()) {
                            ThemedButton(
                                onClick = {
                                    customUrlDraft = ""
                                    host.parcelAudio.setCustomMusicUrl("")
                                },
                                modifier =
                                Modifier
                                    .defaultMinSize(
                                        minHeight = 48.dp,
                                    ).testTag("sound_custom_stream_clear"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Text(stringResource(R.string.world_sound_use_parcel_stream))
                            }
                        }
                    }
                }
            }

            item(key = "local_3d_sounds") {
                ThemedToolPanel(
                    title = "3D In-World Local Sounds",
                    subtitle = if (cfg.effectiveSoundOn) "$playing active channel(s) · Short & 30s loops" else "Off",
                ) {
                    ThemedSwitchRow(
                        title = "3D object & ambient sounds",
                        summary =
                        "Distance rolloff + constant-power stereo panning; " +
                            "hybrid engine plays both short effects and 10–30s ambient loops.",
                        checked = cfg.soundOn,
                        onCheckedChange = { on -> host.setAudio { it.copy(soundOn = on) } },
                        modifier = Modifier.testTag("sound_3d_switch"),
                    )
                    ThemedLabeledSlider(
                        label = "3D object and ambient sound volume",
                        value = cfg.soundVolume,
                        onValueChange = { v -> host.setAudio { it.copy(soundVolume = v) } },
                        enabled = cfg.effectiveSoundOn,
                        unit = SliderValueUnit.PERCENT,
                        sliderModifier = Modifier.testTag("sound_3d_slider"),
                    )
                    ThemedSwitchRow(
                        title = "Spatialize from Camera (Ears at Camera)",
                        summary = if (cfg.earsAtCamera) {
                            "3D panning follows your camera position & look direction"
                        } else {
                            "3D panning follows your avatar body position & facing"
                        },
                        checked = cfg.earsAtCamera,
                        onCheckedChange = { on -> host.setAudio { it.copy(earsAtCamera = on) } },
                        modifier = Modifier.testTag("sound_ears_camera_switch"),
                    )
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
                    if (activeSources.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text(
                            stringResource(R.string.world_sound_active_nearby_sound_sources),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        for (src in activeSources.take(8)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Filled.GraphicEq,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        src.label,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "${"%.1f".format(
                                            src.distanceMeters,
                                        )} m · ${if (src.looping) "looping" else "one-shot"} · ${(src.loudness * 100).roundToInt()}%",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                val muteTarget = src.objectId ?: src.ownerId
                                if (muteTarget != null) {
                                    ThemedEntityIconButton(
                                        actionLabel = "Mute sound source",
                                        entityName = src.label,
                                        icon = Icons.Filled.Block,
                                        tint = MaterialTheme.colorScheme.error,
                                        onClick = {
                                            host.session.muteEntity(
                                                id = muteTarget,
                                                name = src.label,
                                                isObject = src.objectId != null,
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }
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
                            onClick = { host.uiSounds.playPreview(UiSoundEffect.CHAT_MESSAGE) },
                            enabled = cfg.effectiveUiOn && !chatToneSilent,
                            stateDescription = if (chatToneSilent) silentToneLabel else null,
                            playInteractionSound = false,
                            modifier = Modifier.testTag("sound_test_chat"),
                        )
                        ThemedHudChip(
                            label = stringResource(R.string.sound_ui_preview_im),
                            icon = if (imToneSilent) Icons.AutoMirrored.Filled.VolumeOff else Icons.Filled.PlayArrow,
                            onClick = { host.uiSounds.playPreview(UiSoundEffect.IM_RECEIVED) },
                            enabled = cfg.effectiveUiOn && !imToneSilent,
                            stateDescription = if (imToneSilent) silentToneLabel else null,
                            playInteractionSound = false,
                            modifier = Modifier.testTag("sound_test_im"),
                        )
                        ThemedHudChip(
                            label = stringResource(R.string.sound_ui_preview_offer),
                            icon = if (offerToneSilent) Icons.AutoMirrored.Filled.VolumeOff else Icons.Filled.PlayArrow,
                            onClick = { host.uiSounds.playPreview(UiSoundEffect.OFFER_RECEIVED) },
                            enabled = cfg.effectiveUiOn && !offerToneSilent,
                            stateDescription = if (offerToneSilent) silentToneLabel else null,
                            playInteractionSound = false,
                            modifier = Modifier.testTag("sound_test_offer"),
                        )
                        ThemedHudChip(
                            label = stringResource(R.string.sound_ui_preview_payment),
                            icon = Icons.Filled.PlayArrow,
                            onClick = { host.uiSounds.playPreview(UiSoundEffect.PAYMENT) },
                            enabled = cfg.effectiveUiOn,
                            playInteractionSound = false,
                            modifier = Modifier.testTag("sound_test_payment"),
                        )
                        ThemedHudChip(
                            label = stringResource(R.string.sound_ui_preview_teleport),
                            icon = Icons.Filled.PlayArrow,
                            onClick = { host.uiSounds.playPreview(UiSoundEffect.TELEPORT) },
                            enabled = cfg.effectiveUiOn,
                            playInteractionSound = false,
                            modifier = Modifier.testTag("sound_test_tp"),
                        )
                        ThemedHudChip(
                            label = stringResource(R.string.sound_ui_preview_shutter),
                            icon = Icons.Filled.PlayArrow,
                            onClick = { host.uiSounds.playPreview(UiSoundEffect.SNAPSHOT_SHUTTER) },
                            enabled = cfg.effectiveUiOn,
                            playInteractionSound = false,
                            modifier = Modifier.testTag("sound_test_shutter"),
                        )
                        ThemedHudChip(
                            label = stringResource(R.string.sound_preview_tab_drawer_cue),
                            onClick = {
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

            item(key = "parcel_media") {
                val media = audio.media
                ThemedToolPanel(
                    title = "Parcel Media (Audio & Video)",
                    subtitle =
                    if (media ==
                        null
                    ) {
                        "None on parcel"
                    } else {
                        statusText(audio.mediaStatus, audio.mediaMessage, cfg.effectiveMediaOn)
                    },
                ) {
                    ThemedSwitchRow(
                        title = "Parcel media audio & video",
                        checked = cfg.mediaOn,
                        onCheckedChange = { on -> host.setAudio { it.copy(mediaOn = on) } },
                        modifier = Modifier.testTag("sound_media_switch"),
                    )
                    ThemedLabeledSlider(
                        label = "Parcel media volume",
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
                                "(texture only, no URL)"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val kind =
                            when {
                                media.isAudioOnly -> "Audio"
                                media.type.isNotBlank() -> media.type
                                else -> "Video or web page"
                            }
                        val size = if (media.width > 0 && media.height > 0) " · ${media.width}×${media.height}" else ""
                        Text(
                            "$kind$size" + if (media.loop) " · loops" else "",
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
                                Text(if (isMediaPlaying) "Stop Media" else "Play Media")
                            }
                        } else if (media.url.isNotBlank()) {
                            val isVideo = isLikelyVideoUrl(media.url, media.type)
                            val externalUrl = validatedExternalParcelMediaUrl(media.url)
                            if (isVideo || externalUrl != null) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                val overview by host.cacheOverview.collectAsState()
                val soundStats = overview.buckets.firstOrNull { it.bucket == CacheBucket.SOUNDS }
                val streamStats = overview.buckets.firstOrNull { it.bucket == CacheBucket.STREAMING }
                androidx.compose.runtime.LaunchedEffect(Unit) { host.refreshCacheOverview() }
                ThemedToolPanel(
                    title = "Sound & Streaming Disk Caches",
                    subtitle = "Total budget: ${AssetCacheManager.formatBytes(
                        overview.totalLimitBytes,
                    )} (up to 100 GB in Settings)",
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
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemedButton(
                            onClick = { pendingClearBucket = CacheBucket.SOUNDS },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("sound_clear_sounds_cache"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) { Text(stringResource(R.string.world_sound_clear_sounds)) }
                        ThemedButton(
                            onClick = { pendingClearBucket = CacheBucket.STREAMING },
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
        }
    }

    pendingClearBucket?.let { bucket ->
        ConfirmDestructiveDialog(
            title = stringResource(R.string.settings_cache_confirm_clear_bucket_title, bucket.label),
            message = stringResource(R.string.settings_cache_confirm_clear_bucket_message, bucket.label),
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
}

@OptIn(UnstableApi::class)
@Composable
private fun ParcelVideoPlayerDialog(
    host: ViewerHost,
    url: String,
    volume: Float,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    var errorMessage by remember(url) { mutableStateOf<String?>(null) }
    val exo =
        remember(url) {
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
                                        "Video stream unavailable (HTTP $code)"
                                    } else {
                                        "Video playback error: ${error.errorCodeName}"
                                    }
                            }
                        },
                    )
                    setMediaItem(MediaItem.fromUri(url.toUri()))
                    playWhenReady = true
                    prepare()
                }
        }
    DisposableEffect(exo) {
        onDispose {
            host.mediaPlayerFactory.unregister(exo)
            exo.release()
        }
    }
    ThemedDialog(
        title = "Parcel Video Stream",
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

private fun statusText(
    s: StreamStatus,
    message: String?,
    enabled: Boolean,
) = when {
    !enabled -> "Off / Muted"
    s == StreamStatus.ERROR -> message ?: "Could not play"
    s == StreamStatus.PREPARING -> message ?: "Connecting…"
    s == StreamStatus.PLAYING -> "Playing"
    s == StreamStatus.PAUSED -> "Paused"
    else -> "Idle"
}

private data class NotificationCategoryRowSpec(
    val channel: BackgroundNotificationChannel,
    val titleRes: Int,
    val descRes: Int,
    val enabled: Boolean,
    val onEnabledChange: (Boolean) -> Unit,
)

/**
 * Unified five-channel Notification Alerts & Tones panel in [SoundScreen] providing per-category
 * toggles, system ringtone picker selection with versioned API 26+ channel rotation, isolated
 * on-demand tone preview, and direct Android OS channel settings shortcuts.
 */
@Composable
internal fun NotificationAlertsAndTonesPanel(host: ViewerHost) {
    val ctx = LocalContext.current
    val notifyPrivateIm by host.notifyPrivateIm.collectAsState()
    val notifyGroupChat by host.notifyGroupChat.collectAsState()
    val notifyInventoryOffers by host.notifyInventoryOffers.collectAsState()
    val notifyWorldAlerts by host.notifyWorldAlerts.collectAsState()
    val notifyLocalChat by host.notifyLocalChat.collectAsState()
    val notifyRadarAlerts by host.notifyRadarAlerts.collectAsState()
    val notifyMcpApprovals by host.notifyMcpApprovals.collectAsState()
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
                    val defaultRingtoneUri = runCatching {
                        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)?.toString()
                    }.getOrNull() ?: Settings.System.DEFAULT_RINGTONE_URI?.toString()
                    val mappedTone = mapPickedNotificationToneUri(
                        pickedUriString = pickedUri?.toString(),
                        defaultUriString = defaultRingtoneUri,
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

    fun launchTonePicker(channel: BackgroundNotificationChannel, pickerTitle: String) {
        host.stopNotificationTonePreview()
        pendingSpecialPickerKey = null
        pendingPickerChannelName = channel.name
        val defaultUri = runCatching {
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        }.getOrNull() ?: Settings.System.DEFAULT_NOTIFICATION_URI
        val storedTone = toneUris[channel]
        val isSilent = Prefs.isSilentNotificationTone(storedTone)
        val existingUri: Uri? = when {
            isSilent -> null
            !storedTone.isNullOrBlank() -> runCatching { storedTone.toUri() }.getOrNull() ?: defaultUri
            else -> defaultUri
        }
        val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
            putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, pickerTitle)
            if (defaultUri != null) {
                putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, defaultUri)
            }
            putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existingUri)
        }
        val launched = runCatching { ringtonePickerLauncher.launch(intent) }
        if (launched.isFailure) {
            pendingPickerChannelName = null
        }
    }

    fun launchIncomingVoiceCallRingtonePicker(pickerTitle: String) {
        host.stopNotificationTonePreview()
        pendingPickerChannelName = null
        pendingSpecialPickerKey = Prefs.INCOMING_VOICE_CALL_TONE_CHANNEL_ID
        val defaultUri = runCatching {
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        }.getOrNull() ?: Settings.System.DEFAULT_RINGTONE_URI
        val storedTone = incomingVoiceCallRingtoneUri
        val isSilent = Prefs.isSilentNotificationTone(storedTone)
        val existingUri: Uri? = when {
            isSilent -> null
            !storedTone.isNullOrBlank() -> runCatching { storedTone.toUri() }.getOrNull() ?: defaultUri
            else -> defaultUri
        }
        val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
            putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_RINGTONE)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, pickerTitle)
            if (defaultUri != null) {
                putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, defaultUri)
            }
            putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existingUri)
        }
        val launched = runCatching { ringtonePickerLauncher.launch(intent) }
        if (launched.isFailure) {
            pendingSpecialPickerKey = null
        }
    }

    fun launchSpecialNotificationTonePicker(
        specialKey: String,
        storedTone: String?,
        pickerTitle: String,
    ) {
        host.stopNotificationTonePreview()
        pendingPickerChannelName = null
        pendingSpecialPickerKey = specialKey
        val defaultUri = runCatching {
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        }.getOrNull() ?: Settings.System.DEFAULT_NOTIFICATION_URI
        val isSilent = Prefs.isSilentNotificationTone(storedTone)
        val existingUri: Uri? = when {
            isSilent -> null
            !storedTone.isNullOrBlank() -> runCatching { storedTone.toUri() }.getOrNull() ?: defaultUri
            else -> defaultUri
        }
        val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
            putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, pickerTitle)
            if (defaultUri != null) {
                putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, defaultUri)
            }
            putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existingUri)
        }
        val launched = runCatching { ringtonePickerLauncher.launch(intent) }
        if (launched.isFailure) {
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
        host.backgroundNotifications.ensureChannelsRegistered()
        val activeRevision = (revisions[channel] ?: 1).coerceAtLeast(1)
        val _ = runCatching {
            val intent = BackgroundNotificationManager.buildChannelSettingsIntent(
                packageName = ctx.packageName,
                channel = channel,
                revision = activeRevision,
            )
            if (ctx !is Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
        }
    }

    fun openIncomingVoiceCallChannelSettings() {
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
        val activeRevision = incomingVoiceCallChannelRevision
            .coerceAtLeast(app.linkpoint.viewer.voice.VoiceCallNotifications.DEFAULT_INCOMING_CALL_CHANNEL_REVISION)
        if (nm != null) {
            app.linkpoint.viewer.voice.VoiceCallNotifications.ensureChannels(
                context = ctx,
                nm = nm,
                incomingRevision = activeRevision,
                incomingToneUri = incomingVoiceCallRingtoneUri,
            )
        }
        val _ = runCatching {
            val intent = app.linkpoint.viewer.voice.VoiceCallNotifications.buildIncomingChannelSettingsIntent(
                packageName = ctx.packageName,
                revision = activeRevision,
            )
            if (ctx !is Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
        }
    }

    fun openMissedVoiceCallChannelSettings() {
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
        val activeRevision = missedVoiceCallChannelRevision
            .coerceAtLeast(app.linkpoint.viewer.voice.VoiceCallNotifications.DEFAULT_MISSED_CALL_CHANNEL_REVISION)
        if (nm != null) {
            app.linkpoint.viewer.voice.VoiceCallNotifications.ensureChannels(
                context = ctx,
                nm = nm,
                missedRevision = activeRevision,
                missedToneUri = missedVoiceCallToneUri,
            )
        }
        val _ = runCatching {
            val intent = app.linkpoint.viewer.voice.VoiceCallNotifications.buildMissedChannelSettingsIntent(
                packageName = ctx.packageName,
                revision = activeRevision,
            )
            if (ctx !is Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
        }
    }

    fun openAppUpdatesChannelSettings() {
        val activeRevision = appUpdatesChannelRevision
            .coerceAtLeast(app.linkpoint.viewer.update.UpdateNotifications.DEFAULT_CHANNEL_REVISION)
        app.linkpoint.viewer.update.UpdateNotifications.ensureChannel(
            context = ctx,
            revision = activeRevision,
            toneUri = appUpdatesToneUri,
        )
        val _ = runCatching {
            val intent = app.linkpoint.viewer.update.UpdateNotifications.buildChannelSettingsIntent(
                packageName = ctx.packageName,
                revision = activeRevision,
            )
            if (ctx !is Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
        }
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
            val title = stringResource(spec.titleRes)
            val desc = stringResource(spec.descRes)
            val storedUri = toneUris[spec.channel]
            val isSilent = Prefs.isSilentNotificationTone(storedUri)
            val resolvedToneTitle = remember(ctx, storedUri, defaultToneLabel, silentToneLabel) {
                resolveNotificationToneTitle(ctx, storedUri, defaultToneLabel, silentToneLabel)
            }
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
                        desc,
                        resolvedToneTitle,
                    ),
                    checked = spec.enabled,
                    onCheckedChange = spec.onEnabledChange,
                    modifier = Modifier.testTag("sound_notif_${spec.channel.channelId}_switch"),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ThemedButton(
                        onClick = { launchTonePicker(spec.channel, pickerTitle) },
                        enabled = spec.enabled,
                        variant = ThemedButtonVariant.OUTLINED,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.testTag("sound_notif_${spec.channel.channelId}_choose_tone"),
                    ) {
                        Text(
                            text = stringResource(R.string.sound_notif_choose_tone),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    ThemedButton(
                        onClick = { previewTone(spec.channel) },
                        enabled = spec.enabled && !isSilent,
                        variant = ThemedButtonVariant.OUTLINED,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        playInteractionSound = false,
                        modifier = Modifier.testTag("sound_notif_${spec.channel.channelId}_preview"),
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
                        onClick = { openChannelSettings(spec.channel) },
                        enabled = spec.enabled,
                        variant = ThemedButtonVariant.TEXT,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        modifier = Modifier.testTag("sound_notif_${spec.channel.channelId}_os_settings"),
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
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        val voiceTitle = stringResource(R.string.sound_notif_channel_voice_incoming_call_title)
        val voiceDesc = stringResource(R.string.sound_notif_channel_voice_incoming_call_desc)
        val voiceIsSilent = Prefs.isSilentNotificationTone(incomingVoiceCallRingtoneUri)
        val resolvedVoiceToneTitle = remember(ctx, incomingVoiceCallRingtoneUri, defaultToneLabel, silentToneLabel) {
            resolveNotificationToneTitle(ctx, incomingVoiceCallRingtoneUri, defaultToneLabel, silentToneLabel)
        }
        val voicePickerTitle = stringResource(R.string.sound_notif_picker_title, voiceTitle)
        val voicePreviewCd = stringResource(R.string.sound_notif_preview_cd, voiceTitle)
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedSwitchRow(
                title = voiceTitle,
                summary = stringResource(
                    R.string.sound_notif_channel_summary_with_tone,
                    voiceDesc,
                    resolvedVoiceToneTitle,
                ),
                checked = notifyIncomingVoiceCalls,
                onCheckedChange = host::setNotifyIncomingVoiceCalls,
                modifier = Modifier.testTag("sound_notif_${Prefs.INCOMING_VOICE_CALL_TONE_CHANNEL_ID}_switch"),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedButton(
                    onClick = { launchIncomingVoiceCallRingtonePicker(voicePickerTitle) },
                    enabled = notifyIncomingVoiceCalls,
                    variant = ThemedButtonVariant.OUTLINED,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("sound_notif_${Prefs.INCOMING_VOICE_CALL_TONE_CHANNEL_ID}_choose_tone"),
                ) {
                    Text(
                        text = stringResource(R.string.sound_notif_choose_tone),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ThemedButton(
                    onClick = ::previewIncomingVoiceCallRingtone,
                    enabled = notifyIncomingVoiceCalls && !voiceIsSilent,
                    variant = ThemedButtonVariant.OUTLINED,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    playInteractionSound = false,
                    modifier = Modifier.testTag("sound_notif_${Prefs.INCOMING_VOICE_CALL_TONE_CHANNEL_ID}_preview"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = voicePreviewCd,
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
                    onClick = ::openIncomingVoiceCallChannelSettings,
                    enabled = notifyIncomingVoiceCalls,
                    variant = ThemedButtonVariant.TEXT,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("sound_notif_${Prefs.INCOMING_VOICE_CALL_TONE_CHANNEL_ID}_os_settings"),
                ) {
                    Text(
                        text = stringResource(R.string.sound_notif_os_settings),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        val missedVoiceTitle = stringResource(R.string.sound_notif_channel_voice_missed_call_title)
        val missedVoiceDesc = stringResource(R.string.sound_notif_channel_voice_missed_call_desc)
        val missedVoiceIsSilent = Prefs.isSilentNotificationTone(missedVoiceCallToneUri)
        val resolvedMissedVoiceToneTitle = remember(ctx, missedVoiceCallToneUri, defaultToneLabel, silentToneLabel) {
            resolveNotificationToneTitle(ctx, missedVoiceCallToneUri, defaultToneLabel, silentToneLabel)
        }
        val missedVoicePickerTitle = stringResource(R.string.sound_notif_picker_title, missedVoiceTitle)
        val missedVoicePreviewCd = stringResource(R.string.sound_notif_preview_cd, missedVoiceTitle)
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedSwitchRow(
                title = missedVoiceTitle,
                summary = stringResource(
                    R.string.sound_notif_channel_summary_with_tone,
                    missedVoiceDesc,
                    resolvedMissedVoiceToneTitle,
                ),
                checked = notifyMissedVoiceCalls,
                onCheckedChange = host::setNotifyMissedVoiceCalls,
                modifier = Modifier.testTag("sound_notif_${Prefs.MISSED_VOICE_CALL_TONE_CHANNEL_ID}_switch"),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedButton(
                    onClick = {
                        launchSpecialNotificationTonePicker(
                            specialKey = Prefs.MISSED_VOICE_CALL_TONE_CHANNEL_ID,
                            storedTone = missedVoiceCallToneUri,
                            pickerTitle = missedVoicePickerTitle,
                        )
                    },
                    enabled = notifyMissedVoiceCalls,
                    variant = ThemedButtonVariant.OUTLINED,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("sound_notif_${Prefs.MISSED_VOICE_CALL_TONE_CHANNEL_ID}_choose_tone"),
                ) {
                    Text(
                        text = stringResource(R.string.sound_notif_choose_tone),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ThemedButton(
                    onClick = ::previewMissedVoiceCallTone,
                    enabled = notifyMissedVoiceCalls && !missedVoiceIsSilent,
                    variant = ThemedButtonVariant.OUTLINED,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    playInteractionSound = false,
                    modifier = Modifier.testTag("sound_notif_${Prefs.MISSED_VOICE_CALL_TONE_CHANNEL_ID}_preview"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = missedVoicePreviewCd,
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
                    onClick = ::openMissedVoiceCallChannelSettings,
                    enabled = notifyMissedVoiceCalls,
                    variant = ThemedButtonVariant.TEXT,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("sound_notif_${Prefs.MISSED_VOICE_CALL_TONE_CHANNEL_ID}_os_settings"),
                ) {
                    Text(
                        text = stringResource(R.string.sound_notif_os_settings),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        val appUpdatesTitle = stringResource(R.string.sound_notif_channel_app_updates_title)
        val appUpdatesDesc = stringResource(R.string.sound_notif_channel_app_updates_desc)
        val appUpdatesIsSilent = Prefs.isSilentNotificationTone(appUpdatesToneUri)
        val resolvedAppUpdatesToneTitle = remember(ctx, appUpdatesToneUri, defaultToneLabel, silentToneLabel) {
            resolveNotificationToneTitle(ctx, appUpdatesToneUri, defaultToneLabel, silentToneLabel)
        }
        val appUpdatesPickerTitle = stringResource(R.string.sound_notif_picker_title, appUpdatesTitle)
        val appUpdatesPreviewCd = stringResource(R.string.sound_notif_preview_cd, appUpdatesTitle)
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedSwitchRow(
                title = appUpdatesTitle,
                summary = stringResource(
                    R.string.sound_notif_channel_summary_with_tone,
                    appUpdatesDesc,
                    resolvedAppUpdatesToneTitle,
                ),
                checked = notifyAppUpdates,
                onCheckedChange = host::setNotifyAppUpdates,
                modifier = Modifier.testTag("sound_notif_${Prefs.APP_UPDATES_TONE_CHANNEL_ID}_switch"),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedButton(
                    onClick = {
                        launchSpecialNotificationTonePicker(
                            specialKey = Prefs.APP_UPDATES_TONE_CHANNEL_ID,
                            storedTone = appUpdatesToneUri,
                            pickerTitle = appUpdatesPickerTitle,
                        )
                    },
                    enabled = notifyAppUpdates,
                    variant = ThemedButtonVariant.OUTLINED,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("sound_notif_${Prefs.APP_UPDATES_TONE_CHANNEL_ID}_choose_tone"),
                ) {
                    Text(
                        text = stringResource(R.string.sound_notif_choose_tone),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ThemedButton(
                    onClick = ::previewAppUpdatesTone,
                    enabled = notifyAppUpdates && !appUpdatesIsSilent,
                    variant = ThemedButtonVariant.OUTLINED,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    playInteractionSound = false,
                    modifier = Modifier.testTag("sound_notif_${Prefs.APP_UPDATES_TONE_CHANNEL_ID}_preview"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = appUpdatesPreviewCd,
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
                    onClick = ::openAppUpdatesChannelSettings,
                    enabled = notifyAppUpdates,
                    variant = ThemedButtonVariant.TEXT,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("sound_notif_${Prefs.APP_UPDATES_TONE_CHANNEL_ID}_os_settings"),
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
