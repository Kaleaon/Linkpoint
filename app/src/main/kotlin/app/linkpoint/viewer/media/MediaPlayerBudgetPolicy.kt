package app.linkpoint.viewer.media

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierThresholds
import app.linkpoint.viewer.MemoryBudgetProfile

/**
 * Functional role of an `ExoPlayer` instance, used by [MediaPlayerBudgetPolicy] to choose
 * appropriate RAM buffer caps, track selection constraints, and memory-trim behavior.
 */
enum class MediaPlayerRole {
    /** Embedded video overlay (shared media / MOAP or parcel video dialog) rendered over 3D world. */
    VIDEO_OVERLAY,

    /** Audio-only parcel music or parcel audio media stream (`StreamPlayer`). */
    AUDIO_STREAM,
}

/**
 * Maximum adaptive video track dimensions, frame rate, and bitrate.
 * Null fields indicate no cap (full adaptive resolution/frame rate/bitrate).
 */
data class VideoTrackCaps(
    val maxWidth: Int? = null,
    val maxHeight: Int? = null,
    val maxFrameRate: Int? = null,
    val maxBitrate: Int? = null,
) {
    val isUncapped: Boolean
        get() = maxWidth == null && maxHeight == null && maxFrameRate == null && maxBitrate == null
}

/**
 * Resolved Media3 `DefaultLoadControl` and `DefaultTrackSelector` budget for a single player.
 */
data class MediaPlayerBudget(
    val role: MediaPlayerRole,
    val effectiveTier: DeviceTier,
    val minBufferMs: Int,
    val maxBufferMs: Int,
    val bufferForPlaybackMs: Int,
    val bufferForPlaybackAfterRebufferMs: Int,
    val backBufferDurationMs: Int,
    val retainBackBufferFromKeyframe: Boolean,
    val targetBufferBytes: Int,
    val prioritizeTimeOverSizeThresholds: Boolean,
    val disableVideoTrack: Boolean,
    val videoTrackCaps: VideoTrackCaps?,
)

/**
 * Pure-JVM policy mapping [DeviceTier], [MemoryBudgetProfile], and [MediaPlayerRole] to explicit
 * Media3 buffer byte ceilings, duration bounds, back-buffer limits, and adaptive video track caps.
 */
object MediaPlayerBudgetPolicy {
    const val BYTES_PER_MIB: Int = 1024 * 1024

    // Constrained tier caps
    const val CONSTRAINED_VIDEO_MIN_BUFFER_MS: Int = 5_000
    const val CONSTRAINED_VIDEO_MAX_BUFFER_MS: Int = 12_000
    const val CONSTRAINED_VIDEO_PLAYBACK_BUFFER_MS: Int = 1_500
    const val CONSTRAINED_VIDEO_REBUFFER_MS: Int = 2_500
    const val CONSTRAINED_VIDEO_BACK_BUFFER_MS: Int = 0
    const val CONSTRAINED_VIDEO_TARGET_BUFFER_BYTES: Int = 8 * BYTES_PER_MIB

    const val CONSTRAINED_AUDIO_MIN_BUFFER_MS: Int = 4_000
    const val CONSTRAINED_AUDIO_MAX_BUFFER_MS: Int = 10_000
    const val CONSTRAINED_AUDIO_PLAYBACK_BUFFER_MS: Int = 1_500
    const val CONSTRAINED_AUDIO_REBUFFER_MS: Int = 2_500
    const val CONSTRAINED_AUDIO_BACK_BUFFER_MS: Int = 0
    const val CONSTRAINED_AUDIO_TARGET_BUFFER_BYTES: Int = 2 * BYTES_PER_MIB

    // Standard tier caps
    const val STANDARD_VIDEO_MIN_BUFFER_MS: Int = 10_000
    const val STANDARD_VIDEO_MAX_BUFFER_MS: Int = 20_000
    const val STANDARD_VIDEO_PLAYBACK_BUFFER_MS: Int = 2_000
    const val STANDARD_VIDEO_REBUFFER_MS: Int = 4_000
    const val STANDARD_VIDEO_BACK_BUFFER_MS: Int = 5_000
    const val STANDARD_VIDEO_TARGET_BUFFER_BYTES: Int = 24 * BYTES_PER_MIB

    const val STANDARD_AUDIO_MIN_BUFFER_MS: Int = 6_000
    const val STANDARD_AUDIO_MAX_BUFFER_MS: Int = 15_000
    const val STANDARD_AUDIO_PLAYBACK_BUFFER_MS: Int = 1_500
    const val STANDARD_AUDIO_REBUFFER_MS: Int = 3_000
    const val STANDARD_AUDIO_BACK_BUFFER_MS: Int = 0
    const val STANDARD_AUDIO_TARGET_BUFFER_BYTES: Int = 4 * BYTES_PER_MIB

    // High-end tier caps
    const val HIGH_END_VIDEO_MIN_BUFFER_MS: Int = 15_000
    const val HIGH_END_VIDEO_MAX_BUFFER_MS: Int = 30_000
    const val HIGH_END_VIDEO_PLAYBACK_BUFFER_MS: Int = 2_500
    const val HIGH_END_VIDEO_REBUFFER_MS: Int = 5_000
    const val HIGH_END_VIDEO_BACK_BUFFER_MS: Int = 10_000
    const val HIGH_END_VIDEO_TARGET_BUFFER_BYTES: Int = 64 * BYTES_PER_MIB

    const val HIGH_END_AUDIO_MIN_BUFFER_MS: Int = 10_000
    const val HIGH_END_AUDIO_MAX_BUFFER_MS: Int = 20_000
    const val HIGH_END_AUDIO_PLAYBACK_BUFFER_MS: Int = 2_000
    const val HIGH_END_AUDIO_REBUFFER_MS: Int = 4_000
    const val HIGH_END_AUDIO_BACK_BUFFER_MS: Int = 0
    const val HIGH_END_AUDIO_TARGET_BUFFER_BYTES: Int = 8 * BYTES_PER_MIB

    val CONSTRAINED_VIDEO_TRACK_CAPS: VideoTrackCaps = VideoTrackCaps(
        maxWidth = 854,
        maxHeight = 480,
        maxFrameRate = 30,
        maxBitrate = 1_500_000,
    )

    val STANDARD_VIDEO_TRACK_CAPS: VideoTrackCaps = VideoTrackCaps(
        maxWidth = 1280,
        maxHeight = 720,
        maxFrameRate = 60,
        maxBitrate = 4_000_000,
    )

    val HIGH_END_VIDEO_TRACK_CAPS: VideoTrackCaps = VideoTrackCaps(
        maxWidth = null,
        maxHeight = null,
        maxFrameRate = null,
        maxBitrate = null,
    )

    fun resolve(
        deviceTier: DeviceTier,
        memoryBudgetProfile: MemoryBudgetProfile,
        role: MediaPlayerRole,
    ): MediaPlayerBudget {
        val effectiveTier = effectiveTierFor(deviceTier, memoryBudgetProfile)
        return when (role) {
            MediaPlayerRole.VIDEO_OVERLAY -> resolveVideoOverlay(effectiveTier)
            MediaPlayerRole.AUDIO_STREAM -> resolveAudioStream(effectiveTier)
        }
    }

    internal fun effectiveTierFor(
        deviceTier: DeviceTier,
        memoryBudgetProfile: MemoryBudgetProfile,
    ): DeviceTier {
        if (deviceTier == DeviceTier.CONSTRAINED) return DeviceTier.CONSTRAINED
        val isConstrainedMemory =
            memoryBudgetProfile.isLowRamDevice ||
                memoryBudgetProfile.maxHeapBytes < MemoryBudgetProfile.HIGH_END_HEAP_THRESHOLD_BYTES ||
                memoryBudgetProfile.totalDeviceRamBytes in 1L..DeviceTierThresholds.CONSTRAINED_MAX_RAM_BYTES
        return if (isConstrainedMemory) DeviceTier.CONSTRAINED else deviceTier
    }

    private fun resolveVideoOverlay(tier: DeviceTier): MediaPlayerBudget = when (tier) {
        DeviceTier.CONSTRAINED -> MediaPlayerBudget(
            role = MediaPlayerRole.VIDEO_OVERLAY,
            effectiveTier = tier,
            minBufferMs = CONSTRAINED_VIDEO_MIN_BUFFER_MS,
            maxBufferMs = CONSTRAINED_VIDEO_MAX_BUFFER_MS,
            bufferForPlaybackMs = CONSTRAINED_VIDEO_PLAYBACK_BUFFER_MS,
            bufferForPlaybackAfterRebufferMs = CONSTRAINED_VIDEO_REBUFFER_MS,
            backBufferDurationMs = CONSTRAINED_VIDEO_BACK_BUFFER_MS,
            retainBackBufferFromKeyframe = false,
            targetBufferBytes = CONSTRAINED_VIDEO_TARGET_BUFFER_BYTES,
            prioritizeTimeOverSizeThresholds = false,
            disableVideoTrack = false,
            videoTrackCaps = CONSTRAINED_VIDEO_TRACK_CAPS,
        )

        DeviceTier.STANDARD -> MediaPlayerBudget(
            role = MediaPlayerRole.VIDEO_OVERLAY,
            effectiveTier = tier,
            minBufferMs = STANDARD_VIDEO_MIN_BUFFER_MS,
            maxBufferMs = STANDARD_VIDEO_MAX_BUFFER_MS,
            bufferForPlaybackMs = STANDARD_VIDEO_PLAYBACK_BUFFER_MS,
            bufferForPlaybackAfterRebufferMs = STANDARD_VIDEO_REBUFFER_MS,
            backBufferDurationMs = STANDARD_VIDEO_BACK_BUFFER_MS,
            retainBackBufferFromKeyframe = false,
            targetBufferBytes = STANDARD_VIDEO_TARGET_BUFFER_BYTES,
            prioritizeTimeOverSizeThresholds = false,
            disableVideoTrack = false,
            videoTrackCaps = STANDARD_VIDEO_TRACK_CAPS,
        )

        DeviceTier.HIGH_END -> MediaPlayerBudget(
            role = MediaPlayerRole.VIDEO_OVERLAY,
            effectiveTier = tier,
            minBufferMs = HIGH_END_VIDEO_MIN_BUFFER_MS,
            maxBufferMs = HIGH_END_VIDEO_MAX_BUFFER_MS,
            bufferForPlaybackMs = HIGH_END_VIDEO_PLAYBACK_BUFFER_MS,
            bufferForPlaybackAfterRebufferMs = HIGH_END_VIDEO_REBUFFER_MS,
            backBufferDurationMs = HIGH_END_VIDEO_BACK_BUFFER_MS,
            retainBackBufferFromKeyframe = false,
            targetBufferBytes = HIGH_END_VIDEO_TARGET_BUFFER_BYTES,
            prioritizeTimeOverSizeThresholds = false,
            disableVideoTrack = false,
            videoTrackCaps = HIGH_END_VIDEO_TRACK_CAPS,
        )
    }

    private fun resolveAudioStream(tier: DeviceTier): MediaPlayerBudget = when (tier) {
        DeviceTier.CONSTRAINED -> MediaPlayerBudget(
            role = MediaPlayerRole.AUDIO_STREAM,
            effectiveTier = tier,
            minBufferMs = CONSTRAINED_AUDIO_MIN_BUFFER_MS,
            maxBufferMs = CONSTRAINED_AUDIO_MAX_BUFFER_MS,
            bufferForPlaybackMs = CONSTRAINED_AUDIO_PLAYBACK_BUFFER_MS,
            bufferForPlaybackAfterRebufferMs = CONSTRAINED_AUDIO_REBUFFER_MS,
            backBufferDurationMs = CONSTRAINED_AUDIO_BACK_BUFFER_MS,
            retainBackBufferFromKeyframe = false,
            targetBufferBytes = CONSTRAINED_AUDIO_TARGET_BUFFER_BYTES,
            prioritizeTimeOverSizeThresholds = false,
            disableVideoTrack = true,
            videoTrackCaps = null,
        )

        DeviceTier.STANDARD -> MediaPlayerBudget(
            role = MediaPlayerRole.AUDIO_STREAM,
            effectiveTier = tier,
            minBufferMs = STANDARD_AUDIO_MIN_BUFFER_MS,
            maxBufferMs = STANDARD_AUDIO_MAX_BUFFER_MS,
            bufferForPlaybackMs = STANDARD_AUDIO_PLAYBACK_BUFFER_MS,
            bufferForPlaybackAfterRebufferMs = STANDARD_AUDIO_REBUFFER_MS,
            backBufferDurationMs = STANDARD_AUDIO_BACK_BUFFER_MS,
            retainBackBufferFromKeyframe = false,
            targetBufferBytes = STANDARD_AUDIO_TARGET_BUFFER_BYTES,
            prioritizeTimeOverSizeThresholds = false,
            disableVideoTrack = true,
            videoTrackCaps = null,
        )

        DeviceTier.HIGH_END -> MediaPlayerBudget(
            role = MediaPlayerRole.AUDIO_STREAM,
            effectiveTier = tier,
            minBufferMs = HIGH_END_AUDIO_MIN_BUFFER_MS,
            maxBufferMs = HIGH_END_AUDIO_MAX_BUFFER_MS,
            bufferForPlaybackMs = HIGH_END_AUDIO_PLAYBACK_BUFFER_MS,
            bufferForPlaybackAfterRebufferMs = HIGH_END_AUDIO_REBUFFER_MS,
            backBufferDurationMs = HIGH_END_AUDIO_BACK_BUFFER_MS,
            retainBackBufferFromKeyframe = false,
            targetBufferBytes = HIGH_END_AUDIO_TARGET_BUFFER_BYTES,
            prioritizeTimeOverSizeThresholds = false,
            disableVideoTrack = true,
            videoTrackCaps = null,
        )
    }
}
