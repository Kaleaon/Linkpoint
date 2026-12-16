package app.linkpoint.viewer.world

import android.app.Activity
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.view.Surface
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.scene.VideoBudgetTier
import app.linkpoint.core.scene.VideoPolicyBlockReason
import app.linkpoint.core.scene.VideoPolicyStopTrigger
import app.linkpoint.core.scene.VideoRecordingPolicy
import app.linkpoint.core.scene.VideoRecordingResolutionCap
import app.linkpoint.core.scene.VideoThermalLevel
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.Renderer
import com.google.android.filament.SwapChain
import com.google.android.filament.SwapChainFlags
import com.google.android.filament.View
import com.google.android.filament.Viewport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.nio.ByteBuffer
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Output resolution presets for HUD-free Phototools viewport video recording.
 */
enum class VideoResolution(
    val key: String,
    val label: String,
    val width: Int,
    val height: Int,
    val bitrateBps: Int,
    val maxFps: Int = VideoFramePacer.DEFAULT_TARGET_FPS,
) {
    SD_480P(
        key = "480p",
        label = "480p",
        width = 848,
        height = 480,
        bitrateBps = 2_500_000,
        maxFps = DeviceTierDefaults.CONSTRAINED_VIDEO_MAX_FPS,
    ),
    HD_720P(
        key = "720p",
        label = "720p",
        width = 1280,
        height = 720,
        bitrateBps = 6_000_000,
        maxFps = DeviceTierDefaults.DEFAULT_VIDEO_MAX_FPS,
    ),
    FHD_1080P(
        key = "1080p",
        label = "1080p",
        width = 1920,
        height = 1080,
        bitrateBps = 12_000_000,
        maxFps = DeviceTierDefaults.DEFAULT_VIDEO_MAX_FPS,
    ),
    ;

    companion object {
        fun byKey(key: String): VideoResolution? = entries.firstOrNull { it.key == key }

        fun maxForTier(deviceTier: DeviceTier): VideoResolution {
            val maxKey = DeviceTierDefaults.forTier(deviceTier).maxVideoPresetKey
            return byKey(maxKey) ?: if (deviceTier == DeviceTier.CONSTRAINED) SD_480P else FHD_1080P
        }

        fun allowedForTier(deviceTier: DeviceTier): List<VideoResolution> {
            val maxPreset = maxForTier(deviceTier)
            return entries.filter { it.ordinal <= maxPreset.ordinal }
        }

        fun clampForTier(
            resolution: VideoResolution,
            deviceTier: DeviceTier,
        ): VideoResolution {
            val maxPreset = maxForTier(deviceTier)
            return if (resolution.ordinal > maxPreset.ordinal) maxPreset else resolution
        }

        fun defaultForTier(deviceTier: DeviceTier): VideoResolution = clampForTier(HD_720P, deviceTier)
    }
}

/**
 * Lifecycle state of [ViewportVideoRecorder].
 */
enum class VideoRecordingState {
    IDLE,
    STARTING,
    RECORDING,
    STOPPING,
    ERROR,
}

/**
 * Reason why an active video recording session stopped.
 */
enum class VideoStopReason {
    USER_STOPPED,
    BACKGROUNDED,
    SEVERE_THERMAL,
    LOW_STORAGE,
    MAX_DURATION_REACHED,
    MAX_FILE_SIZE_REACHED,
    ENCODER_ERROR,
    RENDERER_DESTROYED,
    DURATION_LIMIT,
    POWER_OR_THERMAL_POLICY,
}

internal fun VideoResolution.toPolicyCap(): VideoRecordingResolutionCap = when (this) {
    VideoResolution.SD_480P,
    VideoResolution.HD_720P,
    -> VideoRecordingResolutionCap.HD_720P

    VideoResolution.FHD_1080P -> VideoRecordingResolutionCap.FHD_1080P
}

internal fun VideoRecordingResolutionCap.toVideoResolution(): VideoResolution = when (this) {
    VideoRecordingResolutionCap.HD_720P -> VideoResolution.HD_720P
    VideoRecordingResolutionCap.FHD_1080P -> VideoResolution.FHD_1080P
}

internal fun ThermalPressure.toVideoThermalLevel(): VideoThermalLevel = when (this) {
    ThermalPressure.NONE -> VideoThermalLevel.NONE
    ThermalPressure.ELEVATED -> VideoThermalLevel.ELEVATED
    ThermalPressure.THROTTLING -> VideoThermalLevel.THROTTLING
}

internal fun AdaptiveFrameGovernor.BudgetTier.toVideoBudgetTier(): VideoBudgetTier = when (this) {
    AdaptiveFrameGovernor.BudgetTier.FULL -> VideoBudgetTier.FULL
    AdaptiveFrameGovernor.BudgetTier.BALANCED -> VideoBudgetTier.BALANCED
    AdaptiveFrameGovernor.BudgetTier.CONSERVE -> VideoBudgetTier.CONSERVE
}

internal fun VideoPolicyStopTrigger.toVideoStopReason(): VideoStopReason = when (this) {
    VideoPolicyStopTrigger.SEVERE_THERMAL -> VideoStopReason.SEVERE_THERMAL
    VideoPolicyStopTrigger.POWER_OR_THERMAL_POLICY -> VideoStopReason.POWER_OR_THERMAL_POLICY
    VideoPolicyStopTrigger.LOW_STORAGE -> VideoStopReason.LOW_STORAGE
    VideoPolicyStopTrigger.DURATION_LIMIT -> VideoStopReason.DURATION_LIMIT
}

internal fun VideoPolicyBlockReason.toVideoStopReason(): VideoStopReason = when (this) {
    VideoPolicyBlockReason.INSUFFICIENT_STORAGE -> VideoStopReason.LOW_STORAGE

    VideoPolicyBlockReason.CONSTRAINED_DEVICE,
    VideoPolicyBlockReason.LOW_GRAPHICS_PRESET,
    VideoPolicyBlockReason.BATTERY_SAVER,
    VideoPolicyBlockReason.THERMAL_THROTTLING,
    VideoPolicyBlockReason.CONSERVE_BUDGET,
    VideoPolicyBlockReason.GPU_OVERLOADED,
    -> VideoStopReason.POWER_OR_THERMAL_POLICY
}

/**
 * Descriptor of a finalized MP4 clip saved into `Movies/Linkpoint` via [MediaStore.Video].
 */
data class SavedVideoClip(
    val uri: Uri,
    val displayName: String,
    val durationMs: Long,
    val resolution: VideoResolution,
    val shareCaption: String?,
)

/**
 * Immutable UI-observable snapshot of [ViewportVideoRecorder] state.
 */
data class VideoRecordingSnapshot(
    val state: VideoRecordingState = VideoRecordingState.IDLE,
    val resolution: VideoResolution = VideoResolution.HD_720P,
    val elapsedMs: Long = 0L,
    val encodedFrames: Int = 0,
    val lastSavedClip: SavedVideoClip? = null,
    val lastStopReason: VideoStopReason? = null,
    val lastBlockReason: VideoPolicyBlockReason? = null,
    val errorMessage: String? = null,
) {
    val isRecording: Boolean
        get() = state == VideoRecordingState.RECORDING

    val isBusy: Boolean
        get() = state == VideoRecordingState.STARTING || state == VideoRecordingState.STOPPING
}

/**
 * Pure-JVM frame pacer that caps encoded video output to [targetFps] (default 30 fps)
 * while tolerating minor display VSync jitter so 60/90/120 Hz displays hold a steady cadence.
 */
class VideoFramePacer(
    val targetFps: Int = DEFAULT_TARGET_FPS,
    private val jitterToleranceNanos: Long = DEFAULT_JITTER_TOLERANCE_NANOS,
) {
    init {
        require(targetFps > 0) { "targetFps must be positive ($targetFps)" }
        require(jitterToleranceNanos >= 0L) { "jitterToleranceNanos must be non-negative ($jitterToleranceNanos)" }
    }

    val frameIntervalNanos: Long = NANOS_PER_SECOND / targetFps.toLong()
    private val effectiveThresholdNanos: Long = (frameIntervalNanos - jitterToleranceNanos).coerceAtLeast(1L)

    var firstFrameNanos: Long = UNSET_NANOS
        private set

    var lastEncodedFrameNanos: Long = UNSET_NANOS
        private set

    var encodedFrameCount: Int = 0
        private set

    /**
     * Returns `true` if a frame arriving at [frameTimeNanos] should be rendered into the
     * encoder `SwapChain` without exceeding [targetFps].
     */
    fun shouldEncodeFrame(frameTimeNanos: Long): Boolean {
        if (frameTimeNanos <= 0L) return false
        if (lastEncodedFrameNanos == UNSET_NANOS) return true
        if (frameTimeNanos <= lastEncodedFrameNanos) return false
        return (frameTimeNanos - lastEncodedFrameNanos) >= effectiveThresholdNanos
    }

    /**
     * Records that a frame at [frameTimeNanos] was submitted to the encoder `SwapChain`.
     */
    fun recordEncodedFrame(frameTimeNanos: Long) {
        if (firstFrameNanos == UNSET_NANOS) {
            firstFrameNanos = frameTimeNanos
        }
        lastEncodedFrameNanos = frameTimeNanos
        encodedFrameCount++
    }

    /**
     * Elapsed recording duration in milliseconds at [nowNanos], or `0L` before the first frame.
     */
    fun elapsedMs(nowNanos: Long): Long {
        if (firstFrameNanos == UNSET_NANOS || nowNanos <= firstFrameNanos) return 0L
        return (nowNanos - firstFrameNanos) / NANOS_PER_MILLI
    }

    /**
     * Recorded clip duration in milliseconds from first to last encoded frame (at least one
     * frame interval when at least one frame was encoded).
     */
    fun recordedDurationMs(): Long {
        if (encodedFrameCount <= 0 || firstFrameNanos == UNSET_NANOS || lastEncodedFrameNanos == UNSET_NANOS) {
            return 0L
        }
        val spanMs = ((lastEncodedFrameNanos - firstFrameNanos).coerceAtLeast(0L)) / NANOS_PER_MILLI
        val minFrameMs = frameIntervalNanos / NANOS_PER_MILLI
        return maxOf(spanMs, minFrameMs)
    }

    fun reset() {
        firstFrameNanos = UNSET_NANOS
        lastEncodedFrameNanos = UNSET_NANOS
        encodedFrameCount = 0
    }

    companion object {
        const val DEFAULT_TARGET_FPS: Int = 30
        const val NANOS_PER_SECOND: Long = 1_000_000_000L
        const val NANOS_PER_MILLI: Long = 1_000_000L
        const val DEFAULT_JITTER_TOLERANCE_NANOS: Long = 1_500_000L
        private const val UNSET_NANOS: Long = Long.MIN_VALUE
    }
}

/**
 * Pure-JVM state machine enforcing legal [ViewportVideoRecorder] lifecycle transitions.
 */
class VideoRecorderStateMachine {
    var state: VideoRecordingState = VideoRecordingState.IDLE
        private set

    var activeStopReason: VideoStopReason? = null
        private set

    var lastError: String? = null
        private set

    @Synchronized
    fun beginStart(): Boolean {
        if (state != VideoRecordingState.IDLE && state != VideoRecordingState.ERROR) {
            return false
        }
        state = VideoRecordingState.STARTING
        activeStopReason = null
        lastError = null
        return true
    }

    @Synchronized
    fun markStarted(): Boolean {
        if (state != VideoRecordingState.STARTING) {
            return false
        }
        state = VideoRecordingState.RECORDING
        return true
    }

    @Synchronized
    fun beginStop(reason: VideoStopReason): Boolean {
        if (state != VideoRecordingState.RECORDING && state != VideoRecordingState.STARTING) {
            return false
        }
        state = VideoRecordingState.STOPPING
        activeStopReason = reason
        return true
    }

    @Synchronized
    fun markStopped(): Boolean {
        if (state != VideoRecordingState.STOPPING) {
            return false
        }
        state = VideoRecordingState.IDLE
        return true
    }

    @Synchronized
    fun markFailed(
        errorMessage: String,
        reason: VideoStopReason = VideoStopReason.ENCODER_ERROR,
    ) {
        state = VideoRecordingState.ERROR
        activeStopReason = reason
        lastError = errorMessage
    }

    @Synchronized
    fun reset() {
        state = VideoRecordingState.IDLE
        activeStopReason = null
        lastError = null
    }
}

/**
 * MediaStore metadata formatting, clip persistence (`Movies/Linkpoint`), and Android share-sheet
 * helpers for [ViewportVideoRecorder].
 */
object ViewportVideoMediaStore {
    const val MIME_VIDEO_MP4: String = "video/mp4"
    val RELATIVE_MOVIES_DIR: String = "${Environment.DIRECTORY_MOVIES}/Linkpoint"
    private const val FILE_EXTENSION: String = "mp4"
    private val clipTimestampFmt: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US)

    /**
     * Format a sanitized display filename (`Linkpoint_<Region>_yyyyMMdd_HHmmss.mp4` or
     * `Linkpoint_yyyyMMdd_HHmmss.mp4`) respecting [SnapshotMetadata.includeLocation].
     */
    fun formatClipDisplayName(
        metadata: SnapshotMetadata?,
        now: Instant = metadata?.capturedAt ?: Instant.now(),
    ): String {
        val ts = now.atZone(ZoneId.systemDefault()).format(clipTimestampFmt)
        val region = metadata?.effectiveRegionName()
        val rawPrefix = if (region != null) {
            "Linkpoint_${region}_$ts"
        } else {
            "Linkpoint_$ts"
        }
        val safePrefix = SnapshotCapture.sanitizeFileNamePrefix(rawPrefix)
        return "$safePrefix.$FILE_EXTENSION"
    }

    /**
     * Build a concise Second Life metadata description for `MediaStore.Video.Media.DESCRIPTION`
     * honoring the privacy flags in [SnapshotMetadata].
     */
    fun buildVideoDescription(metadata: SnapshotMetadata?): String? {
        if (metadata == null) return null
        val parts = mutableListOf<String>()
        metadata.effectiveDescription()?.let { parts += it }
        val parcel = metadata.effectiveParcelName()
        val region = metadata.effectiveRegionName()
        when {
            parcel != null && region != null && !parcel.equals(region, ignoreCase = true) -> parts += "$parcel — $region"
            region != null -> parts += region
            parcel != null -> parts += parcel
        }
        metadata.effectiveSlurl()?.let { parts += it }
        metadata.effectivePhotographerName()?.let { parts += "Filmed by $it" }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" | ")
    }

    /**
     * Build `ContentValues` for inserting a pending MP4 clip into `Movies/Linkpoint` via
     * [MediaStore.Video.Media.EXTERNAL_CONTENT_URI] with Second Life region/SLURL metadata.
     */
    fun buildVideoContentValues(
        displayName: String,
        metadata: SnapshotMetadata?,
        durationMs: Long,
        resolution: VideoResolution,
        sizeBytes: Long? = null,
    ): ContentValues {
        val title = displayName.removeSuffix(".$FILE_EXTENSION")
        val description = buildVideoDescription(metadata)
        val slurl = metadata?.effectiveSlurl()
        val dateTakenMs = metadata?.capturedAt?.toEpochMilli() ?: System.currentTimeMillis()
        return ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.TITLE, title)
            put(MediaStore.Video.Media.MIME_TYPE, MIME_VIDEO_MP4)
            put(MediaStore.Video.Media.RELATIVE_PATH, RELATIVE_MOVIES_DIR)
            put(MediaStore.Video.Media.IS_PENDING, 1)
            put(MediaStore.Video.Media.WIDTH, resolution.width)
            put(MediaStore.Video.Media.HEIGHT, resolution.height)
            put(MediaStore.Video.Media.DATE_TAKEN, dateTakenMs)
            if (durationMs > 0L) {
                put(MediaStore.Video.Media.DURATION, durationMs)
            }
            if (sizeBytes != null && sizeBytes > 0L) {
                put(MediaStore.Video.Media.SIZE, sizeBytes)
            }
            if (description != null) {
                put(MediaStore.Video.Media.DESCRIPTION, description)
            }
            if (slurl != null) {
                put(MediaStore.Video.Media.TAGS, slurl)
            }
        }
    }

    /**
     * Copy a finalized local MP4 file into `Movies/Linkpoint` via [MediaStore.Video] without
     * requiring storage permissions on Android 10+. Cleans up any pending row on error.
     */
    fun saveVideoFileToMediaStore(
        context: Context,
        sourceFile: File,
        displayName: String,
        metadata: SnapshotMetadata?,
        durationMs: Long,
        resolution: VideoResolution,
    ): Uri? {
        if (!sourceFile.isFile || sourceFile.length() <= 0L) return null
        val resolver = context.contentResolver
        val values = buildVideoContentValues(
            displayName = displayName,
            metadata = metadata,
            durationMs = durationMs,
            resolution = resolution,
            sizeBytes = sourceFile.length(),
        )
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        try {
            val outputStream = resolver.openOutputStream(uri)
            if (outputStream == null) {
                deleteMediaStoreUriQuietly(resolver, uri)
                return null
            }
            outputStream.use { out ->
                sourceFile.inputStream().use { input ->
                    val _ = input.copyTo(out)
                }
            }
            val finalizeValues = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
                put(MediaStore.Video.Media.SIZE, sourceFile.length())
                if (durationMs > 0L) {
                    put(MediaStore.Video.Media.DURATION, durationMs)
                }
            }
            val _ = resolver.update(uri, finalizeValues, null, null)
            return uri
        } catch (_: Exception) {
            deleteMediaStoreUriQuietly(resolver, uri)
            return null
        }
    }

    /**
     * Build a native Android share chooser (`Intent.ACTION_SEND`, `video/mp4`) with optional
     * SLURL caption text matching [SnapshotCapture.buildShareCaption].
     */
    fun buildVideoShareIntent(
        uri: Uri,
        metadata: SnapshotMetadata?,
        chooserTitle: CharSequence,
        addNewTaskFlag: Boolean = false,
    ): Intent = SnapshotCapture.buildShareIntent(
        uri = uri,
        mimeType = MIME_VIDEO_MP4,
        caption = SnapshotCapture.buildShareCaption(metadata),
        chooserTitle = chooserTitle,
        addNewTaskFlag = addNewTaskFlag,
    )

    /**
     * Launch the native Android share sheet for a [SavedVideoClip].
     */
    fun launchVideoShareIntent(
        context: Context,
        clip: SavedVideoClip,
        chooserTitle: CharSequence,
    ) {
        val chooser = SnapshotCapture.buildShareIntent(
            uri = clip.uri,
            mimeType = MIME_VIDEO_MP4,
            caption = clip.shareCaption,
            chooserTitle = chooserTitle,
            addNewTaskFlag = context !is Activity,
        )
        context.startActivity(chooser)
    }

    /**
     * Format elapsed duration milliseconds as `MM:SS` without relying on `Locale.US`.
     */
    fun formatDurationLabel(durationMs: Long): String {
        val totalSeconds = (durationMs.coerceAtLeast(0L)) / 1000L
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        return "${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
    }

    private fun deleteMediaStoreUriQuietly(
        resolver: ContentResolver,
        uri: Uri,
    ) {
        try {
            val _ = resolver.delete(uri, null, null)
        } catch (_: Exception) {
            // Best-effort cleanup so no IS_PENDING = 1 MediaStore row is orphaned.
        }
    }
}

internal interface VideoCodecHandle {
    fun dequeueOutputBuffer(
        bufferInfo: MediaCodec.BufferInfo,
        timeoutUs: Long,
    ): Int

    val outputFormat: MediaFormat

    fun getOutputBuffer(index: Int): ByteBuffer?

    fun releaseOutputBuffer(
        index: Int,
        render: Boolean,
    )

    fun signalEndOfInputStream()

    fun stop()

    fun release()
}

internal interface VideoSurfaceHandle {
    fun release()
}

internal interface VideoMuxerHandle {
    fun addTrack(format: MediaFormat): Int

    fun start()

    fun writeSampleData(
        trackIndex: Int,
        byteBuf: ByteBuffer,
        bufferInfo: MediaCodec.BufferInfo,
    )

    fun stop()

    fun release()
}

internal interface VideoSwapChainHandle {
    val filamentSwapChain: SwapChain?

    fun renderFrame(
        renderer: Renderer?,
        view: View?,
        camera: Camera?,
        fovDegrees: Float,
        displayWidth: Int,
        displayHeight: Int,
        displayAspect: Double,
        near: Float,
        far: Float,
        frameTimeNanos: Long,
        resolution: VideoResolution,
    ): Boolean {
        val sc = filamentSwapChain ?: return false
        val activeRenderer = renderer ?: return false
        val activeView = view ?: return false
        val activeCamera = camera ?: return false
        val videoAspect = resolution.width.toDouble() / resolution.height.coerceAtLeast(1).toDouble()
        var rendered = false
        try {
            activeView.viewport = Viewport(0, 0, resolution.width, resolution.height)
            activeCamera.setProjection(
                fovDegrees.toDouble(),
                videoAspect,
                near.toDouble(),
                far.toDouble(),
                Camera.Fov.VERTICAL,
            )
            if (activeRenderer.beginFrame(sc, frameTimeNanos)) {
                try {
                    activeRenderer.render(activeView)
                    rendered = true
                } finally {
                    activeRenderer.endFrame()
                }
            }
        } finally {
            activeView.viewport = Viewport(0, 0, displayWidth, displayHeight)
            activeCamera.setProjection(
                fovDegrees.toDouble(),
                displayAspect,
                near.toDouble(),
                far.toDouble(),
                Camera.Fov.VERTICAL,
            )
        }
        return rendered
    }

    fun destroy(flushAfter: Boolean)
}

internal data class VideoEncoderSession(
    val codec: VideoCodecHandle,
    val surface: VideoSurfaceHandle,
    val swapChain: VideoSwapChainHandle,
    val muxer: VideoMuxerHandle,
    val tempFile: File,
)

internal interface VideoRecordingBackend {
    fun createSession(
        resolution: VideoResolution,
        targetFps: Int,
        cacheDir: File,
        bitrateBps: Int = resolution.bitrateBps,
    ): VideoEncoderSession
}

private class AndroidVideoRecordingBackend(
    private val engine: Engine,
    private val iFrameIntervalSeconds: Int,
    private val swapChainFlushTimeoutNs: Long,
) : VideoRecordingBackend {
    override fun createSession(
        resolution: VideoResolution,
        targetFps: Int,
        cacheDir: File,
        bitrateBps: Int,
    ): VideoEncoderSession {
        var codec: MediaCodec? = null
        var inputSurface: Surface? = null
        var swapChain: SwapChain? = null
        var muxer: MediaMuxer? = null
        var tempFile: File? = null
        try {
            val format = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC,
                resolution.width,
                resolution.height,
            ).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
                setInteger(MediaFormat.KEY_FRAME_RATE, targetFps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, iFrameIntervalSeconds)
            }
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = codec.createInputSurface()
            codec.start()

            tempFile = File.createTempFile(
                ViewportVideoRecorder.TEMP_CLIP_PREFIX,
                ViewportVideoRecorder.TEMP_CLIP_SUFFIX,
                cacheDir,
            )
            ViewportVideoRecorder.registerActiveTempFile(tempFile)
            muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            swapChain = engine.createSwapChain(inputSurface, SwapChainFlags.CONFIG_DEFAULT)

            val createdCodec = codec
            val createdSurface = inputSurface
            val createdSwapChain = swapChain
            val createdMuxer = muxer
            val createdTempFile = tempFile
            return VideoEncoderSession(
                codec = object : VideoCodecHandle {
                    override fun dequeueOutputBuffer(
                        bufferInfo: MediaCodec.BufferInfo,
                        timeoutUs: Long,
                    ): Int = createdCodec.dequeueOutputBuffer(bufferInfo, timeoutUs)

                    override val outputFormat: MediaFormat
                        get() = createdCodec.outputFormat

                    override fun getOutputBuffer(index: Int): ByteBuffer? = createdCodec.getOutputBuffer(index)

                    override fun releaseOutputBuffer(
                        index: Int,
                        render: Boolean,
                    ) {
                        createdCodec.releaseOutputBuffer(index, render)
                    }

                    override fun signalEndOfInputStream() {
                        createdCodec.signalEndOfInputStream()
                    }

                    override fun stop() {
                        createdCodec.stop()
                    }

                    override fun release() {
                        createdCodec.release()
                    }
                },
                surface = object : VideoSurfaceHandle {
                    override fun release() {
                        createdSurface.release()
                    }
                },
                swapChain = object : VideoSwapChainHandle {
                    override val filamentSwapChain: SwapChain = createdSwapChain

                    override fun destroy(flushAfter: Boolean) {
                        val _ = runCatching { engine.flushAndWait(swapChainFlushTimeoutNs) }
                        val _ = runCatching { engine.destroySwapChain(createdSwapChain) }
                        if (flushAfter) {
                            val _ = runCatching { engine.flushAndWait(swapChainFlushTimeoutNs) }
                        }
                    }
                },
                muxer = object : VideoMuxerHandle {
                    override fun addTrack(format: MediaFormat): Int = createdMuxer.addTrack(format)

                    override fun start() {
                        createdMuxer.start()
                    }

                    override fun writeSampleData(
                        trackIndex: Int,
                        byteBuf: ByteBuffer,
                        bufferInfo: MediaCodec.BufferInfo,
                    ) {
                        createdMuxer.writeSampleData(trackIndex, byteBuf, bufferInfo)
                    }

                    override fun stop() {
                        createdMuxer.stop()
                    }

                    override fun release() {
                        createdMuxer.release()
                    }
                },
                tempFile = createdTempFile,
            )
        } catch (e: Exception) {
            swapChain?.let { sc ->
                val _ = runCatching { engine.flushAndWait(swapChainFlushTimeoutNs) }
                val _ = runCatching { engine.destroySwapChain(sc) }
            }
            codec?.let { c ->
                val _ = runCatching { c.stop() }
                val _ = runCatching { c.release() }
            }
            inputSurface?.let { s -> val _ = runCatching { s.release() } }
            muxer?.let { m -> val _ = runCatching { m.release() } }
            tempFile?.let { f ->
                ViewportVideoRecorder.unregisterActiveTempFile(f)
                val _ = runCatching { f.delete() }
            }
            throw e
        }
    }
}

/**
 * Records HUD-free H.264 MP4 clips directly from Filament's 3D viewport via a dedicated
 * [SwapChain] created from [MediaCodec.createInputSurface] and muxed by [MediaMuxer].
 *
 * Filament calls ([start], [renderFrameIfDue], [stop], [destroy]) MUST run on the Filament
 * engine/UI thread. Encoder output draining, [MediaMuxer] writes, and final
 * [MediaStore.Video] publishing execute on a dedicated single-thread worker so the render
 * loop never stalls on disk I/O.
 */
class ViewportVideoRecorder internal constructor(
    context: Context,
    private val deviceTier: DeviceTier = DeviceTier.STANDARD,
    targetFps: Int = DeviceTierDefaults.forTier(deviceTier).videoMaxFps,
    private val backend: VideoRecordingBackend,
    worker: ExecutorService? = null,
    private val _state: MutableStateFlow<VideoRecordingSnapshot> = MutableStateFlow(
        VideoRecordingSnapshot(resolution = VideoResolution.defaultForTier(deviceTier)),
    ),
    private val maxDurationMs: Long = DeviceTierDefaults.forTier(deviceTier).videoMaxDurationMs,
    private val maxTempFileBytes: Long = DeviceTierDefaults.forTier(deviceTier).videoMaxTempFileBytes,
    private val minFreeDiskBytes: Long = DeviceTierDefaults.forTier(deviceTier).videoMinFreeDiskMb.toLong() * BYTES_PER_MIB,
    private val freeDiskBytesProvider: (File) -> Long = { dir -> defaultAvailableDiskBytes(context.applicationContext, dir) },
    private val dispatchAutoStop: ((() -> Unit) -> Unit)? = null,
) {
    constructor(
        context: Context,
        engine: Engine,
        deviceTier: DeviceTier = DeviceTier.STANDARD,
        targetFps: Int = DeviceTierDefaults.forTier(deviceTier).videoMaxFps,
        _state: MutableStateFlow<VideoRecordingSnapshot> = MutableStateFlow(
            VideoRecordingSnapshot(resolution = VideoResolution.defaultForTier(deviceTier)),
        ),
    ) : this(
        context = context,
        deviceTier = deviceTier,
        targetFps = targetFps,
        backend = AndroidVideoRecordingBackend(
            engine = engine,
            iFrameIntervalSeconds = I_FRAME_INTERVAL_SECONDS,
            swapChainFlushTimeoutNs = SWAP_CHAIN_FLUSH_TIMEOUT_NS,
        ),
        _state = _state,
    )

    private class RecordingResources(
        val codec: VideoCodecHandle,
        val surface: VideoSurfaceHandle,
        val muxer: VideoMuxerHandle,
        val tempFile: File,
    ) {
        private val mediaLock = Any()
        private val mediaReleased = AtomicBoolean(false)
        private val tempFileDeleted = AtomicBoolean(false)
        val sessionEosSeen = AtomicBoolean(false)
        val sessionFaulted = AtomicBoolean(false)

        @Volatile var faultMessage: String? = null

        fun signalEndOfInputStreamIfActive() {
            synchronized(mediaLock) {
                if (mediaReleased.get()) return
                val _ = runCatching { codec.signalEndOfInputStream() }
            }
        }

        fun releaseMediaOnce(
            isMuxerStarted: () -> Boolean,
            onMuxerStateReset: () -> Unit,
        ) {
            synchronized(mediaLock) {
                if (!mediaReleased.compareAndSet(false, true)) return
                val _ = runCatching { codec.stop() }
                val _ = runCatching { codec.release() }
                val _ = runCatching { surface.release() }
                if (isMuxerStarted()) {
                    val _ = runCatching { muxer.stop() }
                }
                val _ = runCatching { muxer.release() }
                onMuxerStateReset()
            }
        }

        fun deleteTempFileOnce() {
            if (!tempFileDeleted.compareAndSet(false, true)) return
            unregisterActiveTempFile(tempFile)
            val _ = runCatching { tempFile.delete() }
        }
    }

    private val appContext: Context = context.applicationContext
    private val stateMachine = VideoRecorderStateMachine()
    private val effectiveTargetFps: Int = minOf(
        targetFps.coerceAtLeast(1),
        DeviceTierDefaults.forTier(deviceTier).videoMaxFps,
    )
    private val framePacer = VideoFramePacer(targetFps = effectiveTargetFps)
    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val workerDelegate: Lazy<ExecutorService> = if (worker != null) {
        lazyOf(worker)
    } else {
        lazy { defaultWorkerExecutor() }
    }
    private val worker: ExecutorService
        get() = workerDelegate.value
    private val resourceLock = Any()
    val state: StateFlow<VideoRecordingSnapshot> = _state.asStateFlow()

    @Volatile private var activeSwapChain: VideoSwapChainHandle? = null

    @Volatile private var activeResources: RecordingResources? = null

    @Volatile var activeResolution: VideoResolution = VideoResolution.defaultForTier(deviceTier)
        private set

    @Volatile var activeBitrateBps: Int = activeResolution.bitrateBps
        private set

    @Volatile private var activeMetadata: SnapshotMetadata? = null

    @Volatile private var drainFuture: Future<*>? = null

    private val drainShouldStop = AtomicBoolean(false)
    private val eosSeen = AtomicBoolean(false)
    private val workerFaulted = AtomicBoolean(false)
    private val pendingAutoStopReason = AtomicReference<VideoStopReason?>(null)

    @Volatile private var muxerStarted: Boolean = false

    @Volatile private var videoTrackIndex: Int = -1

    @Volatile private var lastUiElapsedUpdateNanos: Long = 0L

    @Volatile private var lastStorageCheckNanos: Long = 0L

    @Volatile var activeMaxDurationMs: Long = VideoRecordingPolicy.FULL_MAX_DURATION_MS
        private set

    @Volatile var activeLowStorageStopFloorBytes: Long = VideoRecordingPolicy.MIN_ACTIVE_FREE_STORAGE_BYTES
        private set

    /** Elapsed recording duration in milliseconds at [nowNanos], or `0L` before the first frame. */
    fun currentElapsedMs(nowNanos: Long): Long = framePacer.elapsedMs(nowNanos)

    /**
     * Query available free bytes in `cacheDir` at most once per [STORAGE_CHECK_INTERVAL_NANOS]
     * during active recording so per-frame checks avoid unnecessary `statvfs` syscalls.
     */
    fun sampleFreeStorageBytesIfDue(nowNanos: Long): Long? {
        if (lastStorageCheckNanos != 0L && (nowNanos - lastStorageCheckNanos) < STORAGE_CHECK_INTERVAL_NANOS) {
            return null
        }
        lastStorageCheckNanos = nowNanos
        return runCatching { freeDiskBytesProvider(appContext.cacheDir) }.getOrDefault(0L)
    }

    /**
     * Start recording at [resolution] (clamped to [deviceTier] policy ceilings and capped to the
     * tier frame rate). Must be called on the Filament engine thread. Returns `true` if recording
     * started, `false` if already busy, cache storage is below [minFreeStorageBytes], or encoder
     * setup failed.
     */
    fun start(
        resolution: VideoResolution,
        metadata: SnapshotMetadata? = null,
        bitrateBps: Int = resolution.bitrateBps,
        maxDurationMs: Long = this.maxDurationMs,
        minFreeStorageBytes: Long = minFreeDiskBytes,
        lowStorageStopFloorBytes: Long = VideoRecordingPolicy.MIN_ACTIVE_FREE_STORAGE_BYTES,
    ): Boolean {
        if (!stateMachine.beginStart()) return false
        destroyActiveSwapChainOnFilamentThread(flushAfter = false)
        val effectiveResolution = VideoResolution.clampForTier(resolution, deviceTier)
        val effectiveBitrateBps = bitrateBps.coerceIn(MIN_BITRATE_BPS, effectiveResolution.bitrateBps)
        val effectiveFps = minOf(framePacer.targetFps, effectiveResolution.maxFps)
        val effectiveMaxDurationMs = when {
            this.maxDurationMs > 0L && maxDurationMs > 0L -> minOf(this.maxDurationMs, maxDurationMs)
            maxDurationMs > 0L -> maxDurationMs
            else -> this.maxDurationMs
        }
        val effectiveMinFreeBytes = maxOf(minFreeDiskBytes, minFreeStorageBytes)
        framePacer.reset()
        activeResolution = effectiveResolution
        activeBitrateBps = effectiveBitrateBps
        activeMetadata = metadata
        activeMaxDurationMs = effectiveMaxDurationMs.coerceAtLeast(0L)
        activeLowStorageStopFloorBytes = lowStorageStopFloorBytes.coerceAtLeast(0L)
        lastUiElapsedUpdateNanos = 0L
        lastStorageCheckNanos = 0L
        muxerStarted = false
        videoTrackIndex = -1
        drainShouldStop.set(false)
        eosSeen.set(false)
        workerFaulted.set(false)
        pendingAutoStopReason.set(null)
        _state.value = _state.value.copy(
            state = VideoRecordingState.STARTING,
            resolution = effectiveResolution,
            elapsedMs = 0L,
            encodedFrames = 0,
            lastStopReason = null,
            lastBlockReason = null,
            errorMessage = null,
        )

        val cacheDir = appContext.cacheDir
        val availableBytes = runCatching { freeDiskBytesProvider(cacheDir) }.getOrDefault(0L)
        if (effectiveMinFreeBytes > 0L && availableBytes < effectiveMinFreeBytes) {
            val requiredMb = ((effectiveMinFreeBytes + BYTES_PER_MIB - 1L) / BYTES_PER_MIB).coerceAtLeast(1L)
            val message = "Not enough free storage to record video (at least $requiredMb MB free required)"
            stateMachine.markFailed(message, VideoStopReason.LOW_STORAGE)
            _state.value = _state.value.copy(
                state = VideoRecordingState.ERROR,
                lastStopReason = VideoStopReason.LOW_STORAGE,
                errorMessage = message,
            )
            return false
        }

        var session: VideoEncoderSession? = null
        var resources: RecordingResources? = null
        try {
            session = backend.createSession(
                resolution = effectiveResolution,
                targetFps = effectiveFps,
                cacheDir = cacheDir,
                bitrateBps = effectiveBitrateBps,
            )
            registerActiveTempFile(session.tempFile)
            resources = RecordingResources(
                codec = session.codec,
                surface = session.surface,
                muxer = session.muxer,
                tempFile = session.tempFile,
            )

            synchronized(resourceLock) {
                activeSwapChain = session.swapChain
                activeResources = resources
            }

            val startedOk = stateMachine.markStarted()
            if (!startedOk) {
                throw IllegalStateException("Recorder state machine rejected transition to RECORDING")
            }

            _state.value = _state.value.copy(
                state = VideoRecordingState.RECORDING,
                resolution = effectiveResolution,
                elapsedMs = 0L,
                encodedFrames = 0,
                errorMessage = null,
            )

            val capturedResources = resources
            drainFuture = worker.submit {
                drainEncoderLoop(capturedResources)
            }
            return true
        } catch (e: Exception) {
            destroyActiveSwapChainOnFilamentThread(flushAfter = false)
            if (resources != null) {
                resources.releaseMediaOnce(
                    isMuxerStarted = { muxerStarted },
                    onMuxerStateReset = {
                        muxerStarted = false
                        videoTrackIndex = -1
                    },
                )
                resources.deleteTempFileOnce()
            } else if (session != null) {
                session.swapChain.destroy(flushAfter = false)
                val _ = runCatching { session.codec.stop() }
                val _ = runCatching { session.codec.release() }
                val _ = runCatching { session.surface.release() }
                val _ = runCatching { session.muxer.release() }
                unregisterActiveTempFile(session.tempFile)
                val _ = runCatching { session.tempFile.delete() }
            }
            clearActiveWorkerHandles()
            val message = e.message?.takeIf { it.isNotBlank() } ?: "Video encoder initialization failed"
            stateMachine.markFailed(message, VideoStopReason.ENCODER_ERROR)
            _state.value = _state.value.copy(
                state = VideoRecordingState.ERROR,
                lastStopReason = VideoStopReason.ENCODER_ERROR,
                errorMessage = message,
            )
            return false
        }
    }

    private fun requestAutoStopFromWorker(reason: VideoStopReason) {
        if (!pendingAutoStopReason.compareAndSet(null, reason)) return
        val stopAction = {
            if (stateMachine.state == VideoRecordingState.RECORDING || stateMachine.state == VideoRecordingState.STARTING) {
                stop(reason)
            }
        }
        val dispatcher = dispatchAutoStop
        if (dispatcher != null) {
            dispatcher(stopAction)
        } else {
            val _ = mainHandler.post(stopAction)
        }
    }

    /**
     * Render a second HUD-free Filament frame into the encoder [SwapChain] if recording is active
     * and the frame pacer allows a new frame at [frameTimeNanos].
     *
     * Automatically triggers a clean stop when [maxDurationMs] or [maxTempFileBytes] is reached so
     * the partial clip is finalized and saved to `Movies/Linkpoint`.
     */
    fun renderFrameIfDue(
        renderer: Renderer?,
        view: View?,
        camera: Camera?,
        fovDegrees: Float,
        displayWidth: Int,
        displayHeight: Int,
        displayAspect: Double,
        near: Float,
        far: Float,
        frameTimeNanos: Long,
    ): Boolean {
        if (stateMachine.state != VideoRecordingState.RECORDING) return false
        pendingAutoStopReason.getAndSet(null)?.let { pendingReason ->
            stop(pendingReason)
            return false
        }
        if (activeMaxDurationMs > 0L && framePacer.encodedFrameCount > 0 && framePacer.elapsedMs(frameTimeNanos) >= activeMaxDurationMs) {
            stop(VideoStopReason.MAX_DURATION_REACHED)
            return false
        }
        val sc = activeSwapChain ?: return false
        if (!framePacer.shouldEncodeFrame(frameTimeNanos)) {
            maybeUpdateUiElapsed(frameTimeNanos)
            return false
        }
        val rendered = sc.renderFrame(
            renderer = renderer,
            view = view,
            camera = camera,
            fovDegrees = fovDegrees,
            displayWidth = displayWidth,
            displayHeight = displayHeight,
            displayAspect = displayAspect,
            near = near,
            far = far,
            frameTimeNanos = frameTimeNanos,
            resolution = activeResolution,
        )
        if (rendered) {
            framePacer.recordEncodedFrame(frameTimeNanos)
            maybeUpdateUiElapsed(frameTimeNanos, force = true)
            if (activeMaxDurationMs > 0L && framePacer.elapsedMs(frameTimeNanos) >= activeMaxDurationMs) {
                stop(VideoStopReason.MAX_DURATION_REACHED)
            }
        }
        return rendered
    }

    /**
     * Stop the active recording with [reason]. Must be called on the Filament engine thread.
     * Immediately detaches/destroys the encoder [SwapChain] on the engine thread and asynchronously
     * finalizes + saves the MP4 into `Movies/Linkpoint` on the background encoder worker.
     */
    fun stop(reason: VideoStopReason = VideoStopReason.USER_STOPPED) {
        if (!stateMachine.beginStop(reason)) {
            if (stateMachine.state == VideoRecordingState.ERROR || stateMachine.state == VideoRecordingState.IDLE) {
                destroyActiveSwapChainOnFilamentThread(flushAfter = true)
            }
            return
        }
        pendingAutoStopReason.set(null)

        destroyActiveSwapChainOnFilamentThread(flushAfter = true)

        val resources: RecordingResources?
        val metadata: SnapshotMetadata?
        val resolution: VideoResolution
        val previousDrain: Future<*>?
        synchronized(resourceLock) {
            resources = activeResources
            metadata = activeMetadata
            resolution = activeResolution
            previousDrain = drainFuture
            activeResources = null
            activeMetadata = null
            drainFuture = null
        }

        val durationMs = framePacer.recordedDurationMs()
        val encodedFrames = framePacer.encodedFrameCount

        _state.value = _state.value.copy(
            state = VideoRecordingState.STOPPING,
            elapsedMs = durationMs,
            encodedFrames = encodedFrames,
            lastStopReason = reason,
        )

        resources?.signalEndOfInputStreamIfActive()
        drainShouldStop.set(true)

        val submitResult = runCatching {
            worker.submit {
                finalizeRecordingOnWorker(
                    previousDrain = previousDrain,
                    resources = resources,
                    metadata = metadata,
                    resolution = resolution,
                    durationMs = durationMs,
                    encodedFrames = encodedFrames,
                    reason = reason,
                )
            }
        }
        if (submitResult.isFailure) {
            resources?.releaseMediaOnce(
                isMuxerStarted = { muxerStarted },
                onMuxerStateReset = {
                    muxerStarted = false
                    videoTrackIndex = -1
                },
            )
            resources?.deleteTempFileOnce()
            val message = submitResult.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                ?: "Video encoder worker unavailable"
            stateMachine.markFailed(message, VideoStopReason.ENCODER_ERROR)
            _state.value = _state.value.copy(
                state = VideoRecordingState.ERROR,
                elapsedMs = 0L,
                encodedFrames = 0,
                lastStopReason = VideoStopReason.ENCODER_ERROR,
                errorMessage = message,
            )
        }
    }

    /**
     * Tear down any active recording and shut down the encoder worker. Call from
     * `WorldRenderer.destroy()` on the Filament engine thread.
     */
    fun destroy() {
        stop(VideoStopReason.RENDERER_DESTROYED)
        destroyActiveSwapChainOnFilamentThread(flushAfter = true)
        if (!workerDelegate.isInitialized()) return
        worker.shutdown()
        val _ = runCatching { worker.awaitTermination(DESTROY_WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
        if (!worker.isTerminated) {
            val _ = runCatching { worker.shutdownNow() }
        }
    }

    internal fun recordEncodedFrameForTest(frameTimeNanos: Long) {
        framePacer.recordEncodedFrame(frameTimeNanos)
    }

    private fun destroyActiveSwapChainOnFilamentThread(flushAfter: Boolean) {
        val sc = synchronized(resourceLock) {
            val current = activeSwapChain
            activeSwapChain = null
            current
        }
        sc?.destroy(flushAfter = flushAfter)
    }

    private fun maybeUpdateUiElapsed(
        frameTimeNanos: Long,
        force: Boolean = false,
    ) {
        if (!force && lastUiElapsedUpdateNanos != 0L && (frameTimeNanos - lastUiElapsedUpdateNanos) < UI_TIMER_STEP_NANOS) {
            return
        }
        lastUiElapsedUpdateNanos = frameTimeNanos
        val elapsed = framePacer.elapsedMs(frameTimeNanos)
        val count = framePacer.encodedFrameCount
        val cur = _state.value
        if (cur.state == VideoRecordingState.RECORDING && (cur.elapsedMs != elapsed || cur.encodedFrames != count)) {
            _state.value = cur.copy(elapsedMs = elapsed, encodedFrames = count)
        }
    }

    private fun drainEncoderLoop(resources: RecordingResources) {
        val bufferInfo = MediaCodec.BufferInfo()
        var writtenBytes = 0L
        var sizeCapTriggered = false
        try {
            while (!eosSeen.get()) {
                val status = resources.codec.dequeueOutputBuffer(bufferInfo, DEQUEUE_TIMEOUT_US)
                when {
                    status == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (drainShouldStop.get() || sizeCapTriggered) {
                            // Continue draining briefly until EOS arrives after signalEndOfInputStream().
                            break
                        }
                    }

                    status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            videoTrackIndex = resources.muxer.addTrack(resources.codec.outputFormat)
                            resources.muxer.start()
                            muxerStarted = true
                        }
                    }

                    status >= 0 -> {
                        val encodedData = resources.codec.getOutputBuffer(status)
                        if (!sizeCapTriggered &&
                            encodedData != null &&
                            bufferInfo.size > 0 &&
                            (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                            muxerStarted &&
                            videoTrackIndex >= 0
                        ) {
                            encodedData.position(bufferInfo.offset)
                            encodedData.limit(bufferInfo.offset + bufferInfo.size)
                            resources.muxer.writeSampleData(videoTrackIndex, encodedData, bufferInfo)
                            writtenBytes += bufferInfo.size.toLong()
                            if (maxTempFileBytes > 0L &&
                                (writtenBytes >= maxTempFileBytes || resources.tempFile.length() >= maxTempFileBytes)
                            ) {
                                sizeCapTriggered = true
                                requestAutoStopFromWorker(VideoStopReason.MAX_FILE_SIZE_REACHED)
                            }
                        }
                        resources.codec.releaseOutputBuffer(status, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            eosSeen.set(true)
                            resources.sessionEosSeen.set(true)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            handleWorkerFault(resources, e)
        }
    }

    private fun drainRemainingUntilEos(resources: RecordingResources) {
        val bufferInfo = MediaCodec.BufferInfo()
        val deadlineNs = System.nanoTime() + EOS_DRAIN_TIMEOUT_NANOS
        try {
            while (!eosSeen.get() && System.nanoTime() < deadlineNs) {
                val status = resources.codec.dequeueOutputBuffer(bufferInfo, DEQUEUE_TIMEOUT_US)
                when {
                    status == MediaCodec.INFO_TRY_AGAIN_LATER -> continue

                    status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            videoTrackIndex = resources.muxer.addTrack(resources.codec.outputFormat)
                            resources.muxer.start()
                            muxerStarted = true
                        }
                    }

                    status >= 0 -> {
                        val encodedData = resources.codec.getOutputBuffer(status)
                        if (encodedData != null && bufferInfo.size > 0 &&
                            (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                            muxerStarted &&
                            videoTrackIndex >= 0
                        ) {
                            encodedData.position(bufferInfo.offset)
                            encodedData.limit(bufferInfo.offset + bufferInfo.size)
                            resources.muxer.writeSampleData(videoTrackIndex, encodedData, bufferInfo)
                        }
                        resources.codec.releaseOutputBuffer(status, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            eosSeen.set(true)
                            resources.sessionEosSeen.set(true)
                            break
                        }
                    }
                }
            }
        } catch (e: Exception) {
            workerFaulted.set(true)
            resources.sessionFaulted.set(true)
            resources.faultMessage = e.message?.takeIf { it.isNotBlank() } ?: "Video encoder drain failed"
        }
    }

    private fun handleWorkerFault(
        resources: RecordingResources,
        error: Exception,
    ) {
        val message = error.message?.takeIf { it.isNotBlank() } ?: "Video encoder failed"
        workerFaulted.set(true)
        resources.sessionFaulted.set(true)
        resources.faultMessage = message

        synchronized(resourceLock) {
            if (activeResources === resources) {
                activeResources = null
                activeMetadata = null
                drainFuture = null
            }
        }
        resources.releaseMediaOnce(
            isMuxerStarted = { muxerStarted },
            onMuxerStateReset = {
                muxerStarted = false
                videoTrackIndex = -1
            },
        )
        resources.deleteTempFileOnce()

        stateMachine.markFailed(message, VideoStopReason.ENCODER_ERROR)
        _state.value = _state.value.copy(
            state = VideoRecordingState.ERROR,
            elapsedMs = 0L,
            encodedFrames = 0,
            lastStopReason = VideoStopReason.ENCODER_ERROR,
            errorMessage = message,
        )
    }

    private fun finalizeRecordingOnWorker(
        previousDrain: Future<*>?,
        resources: RecordingResources?,
        metadata: SnapshotMetadata?,
        resolution: VideoResolution,
        durationMs: Long,
        encodedFrames: Int,
        reason: VideoStopReason,
    ) {
        try {
            if (previousDrain != null) {
                val _ = runCatching { previousDrain.get(EOS_DRAIN_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
            }
            if (resources != null &&
                !eosSeen.get() &&
                !resources.sessionEosSeen.get() &&
                !workerFaulted.get() &&
                !resources.sessionFaulted.get()
            ) {
                drainRemainingUntilEos(resources)
            }
        } finally {
            resources?.releaseMediaOnce(
                isMuxerStarted = { muxerStarted },
                onMuxerStateReset = {
                    muxerStarted = false
                    videoTrackIndex = -1
                },
            )
        }

        if (workerFaulted.get() || resources?.sessionFaulted?.get() == true) {
            resources?.deleteTempFileOnce()
            val faultMessage = resources?.faultMessage ?: "Video encoder failed"
            if (stateMachine.state != VideoRecordingState.ERROR) {
                stateMachine.markFailed(faultMessage, VideoStopReason.ENCODER_ERROR)
            }
            _state.value = _state.value.copy(
                state = VideoRecordingState.ERROR,
                elapsedMs = 0L,
                encodedFrames = 0,
                lastStopReason = VideoStopReason.ENCODER_ERROR,
                errorMessage = faultMessage,
            )
            return
        }

        var savedClip: SavedVideoClip? = null
        var errorMessage: String? = null
        val tempFile = resources?.tempFile
        try {
            if (tempFile != null && encodedFrames > 0 && tempFile.isFile && tempFile.length() > 0L) {
                val displayName = ViewportVideoMediaStore.formatClipDisplayName(metadata)
                val savedUri = ViewportVideoMediaStore.saveVideoFileToMediaStore(
                    context = appContext,
                    sourceFile = tempFile,
                    displayName = displayName,
                    metadata = metadata,
                    durationMs = durationMs,
                    resolution = resolution,
                )
                if (savedUri != null) {
                    savedClip = SavedVideoClip(
                        uri = savedUri,
                        displayName = displayName,
                        durationMs = durationMs,
                        resolution = resolution,
                        shareCaption = SnapshotCapture.buildShareCaption(metadata),
                    )
                } else {
                    errorMessage = "Could not save video clip to Movies/Linkpoint"
                }
            }
        } catch (e: Exception) {
            errorMessage = e.message?.takeIf { it.isNotBlank() } ?: "Could not save video clip"
        } finally {
            resources?.deleteTempFileOnce()
        }

        if (errorMessage != null) {
            stateMachine.markFailed(errorMessage, reason)
            _state.value = _state.value.copy(
                state = VideoRecordingState.ERROR,
                elapsedMs = 0L,
                encodedFrames = 0,
                lastStopReason = reason,
                errorMessage = errorMessage,
            )
        } else {
            val _ = stateMachine.markStopped()
            _state.value = _state.value.copy(
                state = VideoRecordingState.IDLE,
                elapsedMs = 0L,
                encodedFrames = 0,
                lastSavedClip = savedClip ?: _state.value.lastSavedClip,
                lastStopReason = reason,
                errorMessage = null,
            )
        }
    }

    private fun clearActiveWorkerHandles() {
        synchronized(resourceLock) {
            activeResources = null
            activeMetadata = null
            drainFuture = null
        }
    }

    companion object {
        const val TEMP_CLIP_PREFIX: String = "linkpoint_clip_"
        const val TEMP_CLIP_SUFFIX: String = ".mp4"
        private const val BYTES_PER_MIB: Long = 1024L * 1024L
        private const val MIN_BITRATE_BPS: Int = 500_000
        private const val I_FRAME_INTERVAL_SECONDS: Int = 1
        private const val DEQUEUE_TIMEOUT_US: Long = 10_000L
        internal const val EOS_DRAIN_TIMEOUT_MS: Long = 2_000L
        private const val EOS_DRAIN_TIMEOUT_NANOS: Long = EOS_DRAIN_TIMEOUT_MS * 1_000_000L
        internal const val DESTROY_WAIT_TIMEOUT_MS: Long = 3_500L
        private const val UI_TIMER_STEP_NANOS: Long = 250_000_000L
        private const val STORAGE_CHECK_INTERVAL_NANOS: Long = 500_000_000L
        private const val SWAP_CHAIN_FLUSH_TIMEOUT_NS: Long = 800_000_000L

        private val activeTempFilePaths = ConcurrentHashMap.newKeySet<String>()

        private fun canonicalPathOf(file: File): String = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }

        internal fun registerActiveTempFile(file: File) {
            val _ = activeTempFilePaths.add(canonicalPathOf(file))
        }

        internal fun unregisterActiveTempFile(file: File) {
            val _ = activeTempFilePaths.remove(canonicalPathOf(file))
        }

        internal fun defaultAvailableDiskBytes(
            context: Context,
            dir: File,
        ): Long {
            val storageManager = context.getSystemService(StorageManager::class.java)
            if (storageManager != null) {
                val allocatable = runCatching {
                    storageManager.getAllocatableBytes(storageManager.getUuidForPath(dir))
                }.getOrNull()
                if (allocatable != null && allocatable > 0L) {
                    return allocatable
                }
            }
            return runCatching { StatFs(dir.absolutePath).availableBytes }.getOrDefault(0L)
        }

        /**
         * Deletes orphaned `linkpoint_clip_*.mp4` files in [cacheDir] left behind by a previous
         * crash or process kill, while preserving any file currently being recorded (tracked in
         * [activeTempFilePaths] or explicitly passed via [activeFilePath]) and leaving unrelated
         * cache files untouched.
         */
        fun cleanupOrphanClips(
            cacheDir: File,
            activeFilePath: String? = null,
        ): Int {
            if (!cacheDir.isDirectory) return 0
            val explicitKeepPath = activeFilePath
                ?.takeIf { it.isNotBlank() }
                ?.let { canonicalPathOf(File(it)) }
            var deleted = 0
            for (entry in cacheDir.listFiles().orEmpty()) {
                if (!entry.isFile) continue
                val name = entry.name
                if (!name.startsWith(TEMP_CLIP_PREFIX) || !name.endsWith(TEMP_CLIP_SUFFIX)) continue
                val candidatePath = canonicalPathOf(entry)
                if (explicitKeepPath != null && candidatePath == explicitKeepPath) continue
                if (activeTempFilePaths.contains(candidatePath)) continue
                if (runCatching { entry.delete() }.getOrDefault(false)) {
                    deleted++
                }
            }
            return deleted
        }

        private fun defaultWorkerExecutor(): ExecutorService = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "LinkpointVideoEncoder").apply { isDaemon = true }
        }
    }
}
