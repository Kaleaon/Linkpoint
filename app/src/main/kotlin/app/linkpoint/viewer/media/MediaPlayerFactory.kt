package app.linkpoint.viewer.media

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import app.linkpoint.core.DeviceTier
import app.linkpoint.viewer.MemoryBudgetProfile
import java.lang.ref.WeakReference

/**
 * Centralized Media3 [ExoPlayer] factory owned by `ViewerHost`.
 *
 * Every `ExoPlayer` creation site delegates here so buffer durations, byte ceilings, adaptive video
 * track caps, audio-only video-track disabling, and [ActiveExoPlayerRegistry] memory-trim hooks
 * are enforced consistently across all hardware tiers.
 */
@OptIn(UnstableApi::class)
class MediaPlayerFactory internal constructor(
    private val deviceTierProvider: () -> DeviceTier,
    private val memoryBudgetProvider: () -> MemoryBudgetProfile,
    internal val registry: ActiveExoPlayerRegistry,
) {
    fun currentBudget(role: MediaPlayerRole): MediaPlayerBudget = MediaPlayerBudgetPolicy.resolve(
        deviceTier = deviceTierProvider(),
        memoryBudgetProfile = memoryBudgetProvider(),
        role = role,
    )

    fun createPlayer(
        context: Context,
        role: MediaPlayerRole,
        dataSourceFactory: DataSource.Factory,
        audioAttributes: AudioAttributes? = null,
        handleAudioFocus: Boolean = false,
        handleAudioBecomingNoisy: Boolean = false,
        isPrimaryAudio: Boolean = false,
        configureBuilder: (ExoPlayer.Builder) -> Unit = {},
    ): ExoPlayer {
        val budget = currentBudget(role)
        val loadControl = buildLoadControl(budget)
        val trackSelector = buildTrackSelector(context, budget)

        val builder = ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setLoadControl(loadControl)
            .setTrackSelector(trackSelector)
        if (audioAttributes != null) {
            val _ = builder.setAudioAttributes(audioAttributes, handleAudioFocus)
        }
        if (handleAudioBecomingNoisy) {
            val _ = builder.setHandleAudioBecomingNoisy(true)
        }
        configureBuilder(builder)

        val player = builder.build()
        registry.register(
            ExoPlayerManagedAdapter(
                playerRef = WeakReference(player),
                trackSelectorRef = WeakReference(trackSelector),
                role = role,
                isPrimaryAudio = isPrimaryAudio,
            ),
        )
        return player
    }

    fun unregister(player: ExoPlayer) {
        registry.unregisterPlayer(player)
    }

    internal fun buildLoadControl(budget: MediaPlayerBudget): DefaultLoadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            budget.minBufferMs,
            budget.maxBufferMs,
            budget.bufferForPlaybackMs,
            budget.bufferForPlaybackAfterRebufferMs,
        )
        .setTargetBufferBytes(budget.targetBufferBytes)
        .setPrioritizeTimeOverSizeThresholds(budget.prioritizeTimeOverSizeThresholds)
        .setBackBuffer(budget.backBufferDurationMs, budget.retainBackBufferFromKeyframe)
        .build()

    internal fun buildTrackSelector(
        context: Context,
        budget: MediaPlayerBudget,
    ): DefaultTrackSelector = DefaultTrackSelector(context).apply {
        applyBudgetParameters(this, budget)
    }

    internal companion object {
        fun applyBudgetParameters(
            trackSelector: DefaultTrackSelector,
            budget: MediaPlayerBudget,
        ) {
            val paramsBuilder = trackSelector.buildUponParameters()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, budget.disableVideoTrack)
            val caps = budget.videoTrackCaps
            if (!budget.disableVideoTrack && caps != null) {
                applyVideoCapsToBuilder(paramsBuilder, caps)
            }
            trackSelector.setParameters(paramsBuilder)
        }

        fun applyVideoTrackCaps(
            trackSelector: DefaultTrackSelector,
            caps: VideoTrackCaps,
        ) {
            val paramsBuilder = trackSelector.buildUponParameters()
            applyVideoCapsToBuilder(paramsBuilder, caps)
            trackSelector.setParameters(paramsBuilder)
        }

        private fun applyVideoCapsToBuilder(
            paramsBuilder: DefaultTrackSelector.Parameters.Builder,
            caps: VideoTrackCaps,
        ) {
            val width = caps.maxWidth
            val height = caps.maxHeight
            if (width != null && height != null) {
                val _ = paramsBuilder.setMaxVideoSize(width, height)
            } else {
                val _ = paramsBuilder.clearVideoSizeConstraints()
            }
            val fps = caps.maxFrameRate
            val _ = paramsBuilder.setMaxVideoFrameRate(fps ?: Int.MAX_VALUE)
            val bitrate = caps.maxBitrate
            val _ = paramsBuilder.setMaxVideoBitrate(bitrate ?: Int.MAX_VALUE)
        }
    }

    private class ExoPlayerManagedAdapter(
        private val playerRef: WeakReference<ExoPlayer>,
        private val trackSelectorRef: WeakReference<DefaultTrackSelector>,
        override val role: MediaPlayerRole,
        override val isPrimaryAudio: Boolean,
    ) : ManagedExoPlayer {
        override val isAlive: Boolean
            get() = playerRef.get() != null

        override val isPlaying: Boolean
            get() {
                val p = playerRef.get() ?: return false
                return p.isPlaying || p.playWhenReady
            }

        override fun applyVideoTrackCaps(caps: VideoTrackCaps) {
            val selector = trackSelectorRef.get() ?: return
            applyVideoTrackCaps(selector, caps)
        }

        override fun pauseAndClearBuffers() {
            val p = playerRef.get() ?: return
            p.pause()
            p.stop()
        }

        override fun stopPlayback() {
            val p = playerRef.get() ?: return
            p.stop()
        }

        override fun matchesPlayer(player: Any): Boolean = playerRef.get() === player
    }
}
