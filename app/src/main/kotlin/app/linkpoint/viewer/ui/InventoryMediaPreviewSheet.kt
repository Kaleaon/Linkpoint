package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Animation
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.rememberUiAudioPerformer
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.UUID

internal enum class InventoryMediaPreviewKind {
    SOUND,
    ANIMATION,
}

internal sealed interface SoundAssetLoadState {
    data object Loading : SoundAssetLoadState

    data class Ready(val durationMs: Long) : SoundAssetLoadState

    data class Failed(val message: String?) : SoundAssetLoadState
}

internal enum class PreviewPlaybackNotice {
    NONE,
    LOCAL_SOUND,
    WORLD_SOUND,
    LOCAL_ANIMATION,
    WORLD_ANIMATION,
    SOUND_MUTED,
    DISCONNECTED,
}

/**
 * Dedicated themed preview bottom sheet for inventory sounds and animations.
 * Supports local-only playback (zero simulator packets), in-world playback, clean stop/teardown
 * on dismiss/region change/disconnect, and direct AO assignment for animations.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InventoryMediaPreviewSheet(
    item: InventoryItem,
    inv: InventoryState,
    host: ViewerHost,
    onDismiss: () -> Unit,
    onOpenMoreActions: (InventoryItem) -> Unit,
    onAddAnimationToAo: (InventoryItem) -> Unit,
    selfAvatarIdOverride: UUID? = null,
) {
    val resolved = remember(inv, item) { inv.resolveItem(item) }
    val kind = remember(inv, resolved) {
        if (inv.effectiveAssetType(resolved) == InventoryActionLogic.ASSET_SOUND) {
            InventoryMediaPreviewKind.SOUND
        } else {
            InventoryMediaPreviewKind.ANIMATION
        }
    }
    val assetId: UUID? = resolved.assetId?.takeIf { it != Messages.NULL_UUID }
    val audioSettings by host.audioSettings.collectAsState()
    val connectionState by host.session.state.collectAsState()
    val localPreviewSoundId by host.inventorySoundPreview.playingSoundId.collectAsState()

    var soundLoadState by remember(assetId, kind) {
        mutableStateOf<SoundAssetLoadState>(
            if (kind == InventoryMediaPreviewKind.SOUND) {
                val cached = assetId?.let { host.sounds.peek(it) }
                if (cached != null) SoundAssetLoadState.Ready(cached.info.durationMs) else SoundAssetLoadState.Loading
            } else {
                SoundAssetLoadState.Ready(0L)
            },
        )
    }
    var soundRetryNonce by remember(assetId) { mutableIntStateOf(0) }
    var activeLocalAnimAvatarId by remember(assetId) { mutableStateOf<UUID?>(null) }
    var activeWorldAnimId by remember(assetId) { mutableStateOf<UUID?>(null) }
    var transientNotice by remember(assetId) { mutableStateOf(PreviewPlaybackNotice.NONE) }

    fun stopAllPreviews(sendWorldAnimStop: Boolean) {
        if (kind == InventoryMediaPreviewKind.SOUND) {
            host.inventorySoundPreview.stop()
        } else {
            val localAvatarId = activeLocalAnimAvatarId
            if (localAvatarId != null) {
                host.session.scene.clearLocalPreviewAnimation(localAvatarId)
                activeLocalAnimAvatarId = null
            }
            val worldAnim = activeWorldAnimId
            if (worldAnim != null) {
                if (sendWorldAnimStop) {
                    host.session.sendAnimations(listOf(worldAnim to false))
                }
                activeWorldAnimId = null
            }
        }
        transientNotice = PreviewPlaybackNotice.NONE
    }

    // Fetch sound Ogg Vorbis asset & duration metadata on open and on explicit Retry.
    LaunchedEffect(kind, assetId, soundRetryNonce) {
        if (kind != InventoryMediaPreviewKind.SOUND) return@LaunchedEffect
        val validSoundId = assetId
        if (validSoundId == null) {
            soundLoadState = SoundAssetLoadState.Failed(null)
            return@LaunchedEffect
        }
        val forceRetry = soundRetryNonce > 0
        if (!forceRetry) {
            host.sounds.peek(validSoundId)?.let { cached ->
                soundLoadState = SoundAssetLoadState.Ready(cached.info.durationMs)
                return@LaunchedEffect
            }
        }
        soundLoadState = SoundAssetLoadState.Loading
        val result = host.sounds.fetch(validSoundId, forceRetry = forceRetry)
        soundLoadState = result.fold(
            onSuccess = { SoundAssetLoadState.Ready(it.info.durationMs) },
            onFailure = { SoundAssetLoadState.Failed(it.message) },
        )
    }

    // Stop active previews on region change.
    LaunchedEffect(host.session, kind, assetId) {
        var seenFirst = false
        host.session.region
            .map { it?.handle }
            .distinctUntilChanged()
            .collect {
                if (seenFirst) {
                    stopAllPreviews(sendWorldAnimStop = host.session.state.value == ConnectionState.CONNECTED)
                } else {
                    seenFirst = true
                }
            }
    }

    // Stop active previews on disconnect.
    LaunchedEffect(connectionState) {
        if (connectionState != ConnectionState.CONNECTED) {
            stopAllPreviews(sendWorldAnimStop = false)
        }
    }

    // Clear active previews when the sheet leaves composition (dismiss, back press, navigation).
    DisposableEffect(host.session, kind, assetId) {
        onDispose {
            stopAllPreviews(sendWorldAnimStop = host.session.state.value == ConnectionState.CONNECTED)
        }
    }

    val effectiveNotice = when {
        kind == InventoryMediaPreviewKind.SOUND && assetId != null && localPreviewSoundId == assetId -> PreviewPlaybackNotice.LOCAL_SOUND
        kind == InventoryMediaPreviewKind.ANIMATION && activeLocalAnimAvatarId != null -> PreviewPlaybackNotice.LOCAL_ANIMATION
        kind == InventoryMediaPreviewKind.ANIMATION && activeWorldAnimId != null -> PreviewPlaybackNotice.WORLD_ANIMATION
        else -> transientNotice
    }

    val isConnected = connectionState == ConnectionState.CONNECTED
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetPaneTitle = stringResource(
        if (kind == InventoryMediaPreviewKind.SOUND) {
            R.string.inventory_preview_sound_sheet_title
        } else {
            R.string.inventory_preview_animation_sheet_title
        },
    )

    val metadataSubtitle = remember(inv, resolved, kind, soundLoadState) {
        buildPreviewMetadataSubtitle(
            typeLabel = InventoryActionLogic.assetTypeLabel(inv, resolved),
            permissionSummary = if (resolved.isLink) null else resolved.permissionSummary(),
            durationMs = (soundLoadState as? SoundAssetLoadState.Ready)?.durationMs?.takeIf {
                kind == InventoryMediaPreviewKind.SOUND && it > 0L
            },
        )
    }

    ThemedBottomSheet(
        onDismissRequest = {
            stopAllPreviews(sendWorldAnimStop = isConnected)
            onDismiss()
        },
        sheetState = sheetState,
        paneTitleText = sheetPaneTitle,
        modifier = Modifier.testTag("inventory_media_preview_sheet"),
    ) {
        InventoryMediaPreviewSheetContent(
            title = item.name,
            subtitle = metadataSubtitle,
            kind = kind,
            soundLoadState = soundLoadState,
            playbackNotice = effectiveNotice,
            canPlayLocally = when (kind) {
                InventoryMediaPreviewKind.SOUND -> soundLoadState is SoundAssetLoadState.Ready && assetId != null
                InventoryMediaPreviewKind.ANIMATION -> assetId != null
            },
            canPlayInWorld = assetId != null,
            onPlayLocally = {
                val validAssetId = assetId ?: return@InventoryMediaPreviewSheetContent
                if (kind == InventoryMediaPreviewKind.SOUND) {
                    if (!audioSettings.effectiveSoundOn) {
                        transientNotice = PreviewPlaybackNotice.SOUND_MUTED
                    } else if (host.inventorySoundPreview.play(validAssetId)) {
                        transientNotice = PreviewPlaybackNotice.LOCAL_SOUND
                    }
                } else {
                    val targetAvatarId = selfAvatarIdOverride ?: host.session.selfId
                    if (targetAvatarId == null) {
                        transientNotice = PreviewPlaybackNotice.DISCONNECTED
                    } else {
                        val prevWorld = activeWorldAnimId
                        if (prevWorld != null) {
                            host.session.sendAnimations(listOf(prevWorld to false))
                            activeWorldAnimId = null
                        }
                        host.animations.request(validAssetId)
                        host.session.scene.setLocalPreviewAnimation(targetAvatarId, validAssetId)
                        activeLocalAnimAvatarId = targetAvatarId
                        transientNotice = PreviewPlaybackNotice.LOCAL_ANIMATION
                    }
                }
            },
            onPlayInWorld = {
                val validAssetId = assetId ?: return@InventoryMediaPreviewSheetContent
                if (!isConnected) {
                    transientNotice = PreviewPlaybackNotice.DISCONNECTED
                } else if (kind == InventoryMediaPreviewKind.SOUND) {
                    host.inventorySoundPreview.stop()
                    if (host.session.playSoundInWorld(validAssetId)) {
                        transientNotice = PreviewPlaybackNotice.WORLD_SOUND
                    } else {
                        transientNotice = PreviewPlaybackNotice.DISCONNECTED
                    }
                } else {
                    val localAvatarId = activeLocalAnimAvatarId
                    if (localAvatarId != null) {
                        host.session.scene.clearLocalPreviewAnimation(localAvatarId)
                        activeLocalAnimAvatarId = null
                    }
                    host.animations.request(validAssetId)
                    host.session.sendAnimations(listOf(validAssetId to true))
                    activeWorldAnimId = validAssetId
                    transientNotice = PreviewPlaybackNotice.WORLD_ANIMATION
                }
            },
            onStop = {
                stopAllPreviews(sendWorldAnimStop = isConnected)
            },
            onRetryLoad = {
                soundRetryNonce++
            },
            onAddToAo = if (kind == InventoryMediaPreviewKind.ANIMATION) {
                {
                    stopAllPreviews(sendWorldAnimStop = isConnected)
                    onDismiss()
                    onAddAnimationToAo(resolved)
                }
            } else {
                null
            },
            onMoreActions = {
                stopAllPreviews(sendWorldAnimStop = isConnected)
                onDismiss()
                onOpenMoreActions(item)
            },
        )
    }
}

internal fun buildPreviewMetadataSubtitle(
    typeLabel: String,
    permissionSummary: String?,
    durationMs: Long?,
): String = buildString {
    append(typeLabel)
    if (!permissionSummary.isNullOrBlank()) {
        append(" · ")
        append(permissionSummary)
    }
    if (durationMs != null && durationMs > 0L) {
        append(" · ")
        append(InventoryActionLogic.formatAudioDuration(durationMs))
    }
}

@Composable
internal fun InventoryMediaPreviewSheetContent(
    title: String,
    subtitle: String,
    kind: InventoryMediaPreviewKind,
    soundLoadState: SoundAssetLoadState,
    playbackNotice: PreviewPlaybackNotice,
    canPlayLocally: Boolean,
    canPlayInWorld: Boolean,
    onPlayLocally: () -> Unit,
    onPlayInWorld: () -> Unit,
    onStop: () -> Unit,
    onRetryLoad: () -> Unit,
    onAddToAo: (() -> Unit)?,
    onMoreActions: () -> Unit,
) {
    val performUiAudio = rememberUiAudioPerformer()
    val playPrimaryInteractionSound = kind != InventoryMediaPreviewKind.SOUND
    val playStopInteractionSound = !(kind == InventoryMediaPreviewKind.SOUND && playbackNotice == PreviewPlaybackNotice.LOCAL_SOUND)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 16.dp),
    ) {
        // 1. Header Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (kind == InventoryMediaPreviewKind.SOUND) {
                            Icons.AutoMirrored.Filled.VolumeUp
                        } else {
                            Icons.Filled.Animation
                        },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("inventory_preview_title"),
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("inventory_preview_subtitle"),
                )
            }
        }

        // 2. Subtle Horizontal Divider
        HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        // 3. Loading / Error / Playback Status Row
        val showStatusRow = (kind == InventoryMediaPreviewKind.SOUND && soundLoadState !is SoundAssetLoadState.Ready) ||
            playbackNotice != PreviewPlaybackNotice.NONE
        if (showStatusRow) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                when {
                    kind == InventoryMediaPreviewKind.SOUND && soundLoadState is SoundAssetLoadState.Loading -> {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                            modifier = Modifier.testTag("inventory_preview_loading"),
                        ) {
                            LinkpointLoadingState(
                                layout = LinkpointLoadingLayout.Inline,
                                size = 14.dp,
                                label = stringResource(R.string.inventory_preview_status_loading_sound),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                labelStyle = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }

                    kind == InventoryMediaPreviewKind.SOUND && soundLoadState is SoundAssetLoadState.Failed -> {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .testTag("inventory_preview_error"),
                        ) {
                            Text(
                                text = stringResource(R.string.inventory_preview_status_load_failed),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.error,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        ThemedButton(
                            onClick = onRetryLoad,
                            variant = ThemedButtonVariant.TEXT,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("inventory_preview_retry"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(text = stringResource(R.string.action_retry))
                        }
                    }

                    playbackNotice != PreviewPlaybackNotice.NONE -> {
                        val isWarning = playbackNotice == PreviewPlaybackNotice.SOUND_MUTED ||
                            playbackNotice == PreviewPlaybackNotice.DISCONNECTED
                        val pillContainer = if (isWarning) {
                            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)
                        } else {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.15f)
                        }
                        val pillBorder = if (isWarning) {
                            MaterialTheme.colorScheme.error.copy(alpha = 0.35f)
                        } else {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                        }
                        val dotColor = if (isWarning) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primaryContainer
                        }
                        val textColor = if (isWarning) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                        val statusText = when (playbackNotice) {
                            PreviewPlaybackNotice.LOCAL_SOUND ->
                                stringResource(R.string.inventory_preview_status_playing_local_sound)

                            PreviewPlaybackNotice.WORLD_SOUND ->
                                stringResource(R.string.inventory_preview_status_playing_world_sound)

                            PreviewPlaybackNotice.LOCAL_ANIMATION ->
                                stringResource(R.string.inventory_preview_status_playing_local_anim)

                            PreviewPlaybackNotice.WORLD_ANIMATION ->
                                stringResource(R.string.inventory_preview_status_playing_world_anim)

                            PreviewPlaybackNotice.SOUND_MUTED ->
                                stringResource(R.string.inventory_preview_status_sound_muted)

                            PreviewPlaybackNotice.DISCONNECTED ->
                                stringResource(R.string.inventory_preview_status_disconnected)

                            PreviewPlaybackNotice.NONE -> ""
                        }
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = pillContainer,
                            border = BorderStroke(1.dp, pillBorder),
                            modifier = Modifier.testTag("inventory_preview_status_pill"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(dotColor),
                                )
                                Text(
                                    text = statusText,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = textColor,
                                )
                            }
                        }
                    }
                }
            }
        } else {
            Spacer(modifier = Modifier.size(12.dp))
        }

        // 4. Primary Control Row: Two equal-width 48dp pill buttons
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ThemedButton(
                onClick = onPlayLocally,
                variant = ThemedButtonVariant.PRIMARY,
                enabled = canPlayLocally,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                playInteractionSound = playPrimaryInteractionSound,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("inventory_preview_play_local"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Headphones,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.inventory_preview_play_locally),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            ThemedButton(
                onClick = onPlayInWorld,
                variant = ThemedButtonVariant.OUTLINED,
                enabled = canPlayInWorld,
                shape = CircleShape,
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                playInteractionSound = playPrimaryInteractionSound,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("inventory_preview_play_world"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Public,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.inventory_preview_play_in_world),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // 5. Full-width 48dp Subtle Error-Tinted Tonal "Stop" Button
        ThemedButton(
            onClick = onStop,
            variant = ThemedButtonVariant.TONAL,
            shape = CircleShape,
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                contentColor = MaterialTheme.colorScheme.error,
            ),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            playInteractionSound = playStopInteractionSound,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = 12.dp)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("inventory_preview_stop"),
        ) {
            Icon(
                imageVector = Icons.Filled.Stop,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.inventory_preview_stop),
                style = MaterialTheme.typography.labelLarge,
            )
        }

        // 6. Optional Animation AO assignment row
        if (onAddToAo != null) {
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(top = 16.dp),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .clickable(role = Role.Button) {
                        onAddToAo()
                        performUiAudio(UiInteractionSound.BUTTON_TAP)
                    }
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .testTag("inventory_preview_add_to_ao"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.social_info_add_to_client_side_ao),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Icon(
                    imageVector = Icons.Filled.Animation,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // 7. Divider + Compact "More actions" Secondary List Row
        HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .padding(top = if (onAddToAo != null) 0.dp else 16.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .clickable(role = Role.Button) {
                    onMoreActions()
                    performUiAudio(UiInteractionSound.BUTTON_TAP)
                }
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag("inventory_preview_more_actions"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.inventory_preview_more_actions),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
