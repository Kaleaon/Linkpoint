package app.linkpoint.core.scene

/**
 * A single encoded H.264 video or AAC audio sample stored in [GopReplayRingBuffer].
 *
 * Pure-JVM model in `:core` with zero Android framework imports.
 */
data class EncodedReplaySample(
    val isAudio: Boolean,
    val bytes: ByteArray,
    val presentationTimeUs: Long,
    val flags: Int,
    val isKeyFrame: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EncodedReplaySample) return false
        return isAudio == other.isAudio &&
            presentationTimeUs == other.presentationTimeUs &&
            flags == other.flags &&
            isKeyFrame == other.isKeyFrame &&
            bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = isAudio.hashCode()
        result = 31 * result + bytes.contentHashCode()
        result = 31 * result + presentationTimeUs.hashCode()
        result = 31 * result + flags
        result = 31 * result + isKeyFrame.hashCode()
        return result
    }
}

/**
 * Immutable snapshot of rebased video and audio samples extracted from [GopReplayRingBuffer]
 * starting at the oldest retained keyframe with presentation timestamps rebased monotonically
 * from `0` microseconds.
 */
data class ReplayBufferSnapshot(
    val videoSamples: List<EncodedReplaySample>,
    val audioSamples: List<EncodedReplaySample>,
    val durationMs: Long,
    val totalBytes: Long,
    val gopCount: Int,
) {
    val isEmpty: Boolean
        get() = videoSamples.isEmpty()
}

/**
 * Thread-safe, pure-JVM in-memory GOP ring buffer for Instant Replay capture.
 *
 * - Drops video samples arriving before the first keyframe so snapshots always start cleanly on an IDR frame.
 * - Groups video samples into keyframe-bounded GOPs and evicts complete oldest GOPs (plus audio older than
 *   the newly retained oldest keyframe) whenever buffered duration exceeds [maxWindowUs] or total bytes
 *   exceed [maxBytes].
 * - [snapshotRebased] copies out all retained GOPs and aligned audio samples with monotonic 0-based PTS
 *   without stopping or clearing the live ring buffer.
 */
class GopReplayRingBuffer(
    windowSeconds: Int = VideoRecordingPolicy.DEFAULT_REPLAY_WINDOW_SECONDS,
    maxBytes: Long = VideoRecordingPolicy.FULL_REPLAY_BUFFER_BYTES,
) {
    val windowSeconds: Int = windowSeconds.coerceIn(
        VideoRecordingPolicy.MIN_REPLAY_WINDOW_SECONDS,
        VideoRecordingPolicy.MAX_REPLAY_WINDOW_SECONDS,
    )

    val maxWindowUs: Long = this.windowSeconds.toLong() * MICROS_PER_SECOND

    val maxBytes: Long = maxBytes.coerceAtLeast(1L)

    private class GopBucket(
        val startPtsUs: Long,
        var lastPtsUs: Long,
    ) {
        val samples = ArrayList<EncodedReplaySample>()
        var byteSize: Long = 0L

        fun add(sample: EncodedReplaySample) {
            samples.add(sample)
            byteSize += sample.bytes.size.toLong()
            if (sample.presentationTimeUs > lastPtsUs) {
                lastPtsUs = sample.presentationTimeUs
            }
        }
    }

    private val gops = ArrayDeque<GopBucket>()
    private val audioSamples = ArrayDeque<EncodedReplaySample>()
    private var videoBytes: Long = 0L
    private var audioBytes: Long = 0L
    private var evictedGopCountInternal: Int = 0

    @get:Synchronized
    val totalBytes: Long
        get() = videoBytes + audioBytes

    @get:Synchronized
    val gopCount: Int
        get() = gops.size

    @get:Synchronized
    val evictedGopCount: Int
        get() = evictedGopCountInternal

    @get:Synchronized
    val bufferedDurationUs: Long
        get() {
            if (gops.isEmpty()) return 0L
            return (gops.last().lastPtsUs - gops.first().startPtsUs).coerceAtLeast(0L)
        }

    @get:Synchronized
    val bufferedDurationMs: Long
        get() = bufferedDurationUs / 1_000L

    /**
     * Append an encoded H.264 video sample. Non-keyframe samples arriving before the first
     * keyframe are ignored so the buffer always begins on a decodable keyframe.
     */
    @Synchronized
    fun appendVideo(
        bytes: ByteArray,
        presentationTimeUs: Long,
        flags: Int,
        isKeyFrame: Boolean,
    ): Boolean {
        if (bytes.isEmpty()) return false
        val safePtsUs = presentationTimeUs.coerceAtLeast(0L)
        if (!isKeyFrame && gops.isEmpty()) {
            return false
        }
        val sample = EncodedReplaySample(
            isAudio = false,
            bytes = bytes.copyOf(),
            presentationTimeUs = safePtsUs,
            flags = flags,
            isKeyFrame = isKeyFrame,
        )
        if (isKeyFrame) {
            val bucket = GopBucket(startPtsUs = safePtsUs, lastPtsUs = safePtsUs)
            bucket.add(sample)
            gops.addLast(bucket)
        } else {
            gops.last().add(sample)
        }
        videoBytes += sample.bytes.size.toLong()
        evictIfNeeded()
        return true
    }

    /**
     * Append an encoded AAC audio sample. Audio samples are retained and aligned to the oldest
     * retained video keyframe during eviction and snapshotting.
     */
    @Synchronized
    fun appendAudio(
        bytes: ByteArray,
        presentationTimeUs: Long,
        flags: Int,
    ): Boolean {
        if (bytes.isEmpty()) return false
        val safePtsUs = presentationTimeUs.coerceAtLeast(0L)
        val oldestVideoPtsUs = gops.firstOrNull()?.startPtsUs
        if (oldestVideoPtsUs != null && safePtsUs < oldestVideoPtsUs) {
            return false
        }
        val sample = EncodedReplaySample(
            isAudio = true,
            bytes = bytes.copyOf(),
            presentationTimeUs = safePtsUs,
            flags = flags,
            isKeyFrame = false,
        )
        audioSamples.addLast(sample)
        audioBytes += sample.bytes.size.toLong()
        evictIfNeeded()
        return true
    }

    /**
     * Take a consistent snapshot starting at the oldest retained keyframe, rebasing both video
     * and audio presentation timestamps monotonically from `0` microseconds using the oldest
     * retained video keyframe PTS as the shared time origin.
     */
    @Synchronized
    fun snapshotRebased(): ReplayBufferSnapshot = snapshotFromGopIndex(0)

    /**
     * Take a consistent trailing snapshot covering approximately the most recent [trailingDurationMs]
     * milliseconds starting from the keyframe-aligned GOP at or immediately preceding the cutoff,
     * rebasing video and audio presentation timestamps monotonically from `0` microseconds without
     * stopping or mutating the live ring buffer.
     */
    @Synchronized
    fun snapshotTrailingRebased(trailingDurationMs: Long): ReplayBufferSnapshot {
        if (gops.isEmpty() || trailingDurationMs <= 0L) {
            return ReplayBufferSnapshot(
                videoSamples = emptyList(),
                audioSamples = emptyList(),
                durationMs = 0L,
                totalBytes = 0L,
                gopCount = 0,
            )
        }
        val targetSpanUs = trailingDurationMs.coerceAtLeast(1L) * 1_000L
        val newestPtsUs = gops.last().lastPtsUs
        val cutoffPtsUs = (newestPtsUs - targetSpanUs).coerceAtLeast(gops.first().startPtsUs)
        var startGopIndex = gops.lastIndex
        while (startGopIndex > 0 && gops[startGopIndex].startPtsUs > cutoffPtsUs) {
            startGopIndex--
        }
        return snapshotFromGopIndex(startGopIndex)
    }

    private fun snapshotFromGopIndex(startGopIndex: Int): ReplayBufferSnapshot {
        if (gops.isEmpty() || startGopIndex !in gops.indices) {
            return ReplayBufferSnapshot(
                videoSamples = emptyList(),
                audioSamples = emptyList(),
                durationMs = 0L,
                totalBytes = 0L,
                gopCount = 0,
            )
        }
        val originPtsUs = gops[startGopIndex].startPtsUs
        val rebasedVideo = ArrayList<EncodedReplaySample>()
        var lastVideoPtsUs = Long.MIN_VALUE
        var snapshotBytes = 0L
        for (gopIdx in startGopIndex until gops.size) {
            val gop = gops[gopIdx]
            for (sample in gop.samples) {
                var rebasedPtsUs = (sample.presentationTimeUs - originPtsUs).coerceAtLeast(0L)
                if (lastVideoPtsUs != Long.MIN_VALUE && rebasedPtsUs <= lastVideoPtsUs) {
                    rebasedPtsUs = lastVideoPtsUs + 1L
                }
                lastVideoPtsUs = rebasedPtsUs
                val _ = rebasedVideo.add(sample.copy(presentationTimeUs = rebasedPtsUs))
                snapshotBytes += sample.bytes.size.toLong()
            }
        }
        val rebasedAudio = ArrayList<EncodedReplaySample>()
        var lastAudioPtsUs = Long.MIN_VALUE
        for (sample in audioSamples) {
            if (sample.presentationTimeUs < originPtsUs) continue
            var rebasedPtsUs = (sample.presentationTimeUs - originPtsUs).coerceAtLeast(0L)
            if (lastAudioPtsUs != Long.MIN_VALUE && rebasedPtsUs <= lastAudioPtsUs) {
                rebasedPtsUs = lastAudioPtsUs + 1L
            }
            lastAudioPtsUs = rebasedPtsUs
            val _ = rebasedAudio.add(sample.copy(presentationTimeUs = rebasedPtsUs))
            snapshotBytes += sample.bytes.size.toLong()
        }
        val videoSpanUs = if (rebasedVideo.size >= 2) {
            (rebasedVideo.last().presentationTimeUs - rebasedVideo.first().presentationTimeUs).coerceAtLeast(0L)
        } else {
            0L
        }
        val audioSpanUs = if (rebasedAudio.size >= 2) {
            (rebasedAudio.last().presentationTimeUs - rebasedAudio.first().presentationTimeUs).coerceAtLeast(0L)
        } else {
            0L
        }
        val durationMs = maxOf(videoSpanUs, audioSpanUs) / 1_000L
        return ReplayBufferSnapshot(
            videoSamples = rebasedVideo,
            audioSamples = rebasedAudio,
            durationMs = durationMs,
            totalBytes = snapshotBytes,
            gopCount = gops.size - startGopIndex,
        )
    }

    @Synchronized
    fun clear() {
        gops.clear()
        audioSamples.clear()
        videoBytes = 0L
        audioBytes = 0L
    }

    private fun evictIfNeeded() {
        // Evict complete oldest GOPs while duration exceeds window or total bytes exceed ceiling.
        while (gops.size > 1 && (bufferedDurationUs > maxWindowUs || totalBytes > maxBytes)) {
            val removed = gops.removeFirst()
            videoBytes = (videoBytes - removed.byteSize).coerceAtLeast(0L)
            evictedGopCountInternal++
            trimAudioBefore(gops.first().startPtsUs)
        }

        // If audio arrived before any video keyframe, bound audio window & bytes.
        if (gops.isEmpty()) {
            while (audioSamples.isNotEmpty() && audioBytes > maxBytes) {
                val removed = audioSamples.removeFirst()
                audioBytes = (audioBytes - removed.bytes.size.toLong()).coerceAtLeast(0L)
            }
            if (audioSamples.size > 1) {
                val newestAudioPts = audioSamples.last().presentationTimeUs
                while (audioSamples.size > 1 && (newestAudioPts - audioSamples.first().presentationTimeUs) > maxWindowUs) {
                    val removed = audioSamples.removeFirst()
                    audioBytes = (audioBytes - removed.bytes.size.toLong()).coerceAtLeast(0L)
                }
            }
            return
        }

        // Trim any audio older than the oldest retained video keyframe.
        trimAudioBefore(gops.first().startPtsUs)

        // Strict byte-ceiling guardrail if a single oversized GOP + audio exceeds maxBytes.
        while (totalBytes > maxBytes && audioSamples.isNotEmpty()) {
            val removed = audioSamples.removeFirst()
            audioBytes = (audioBytes - removed.bytes.size.toLong()).coerceAtLeast(0L)
        }
        if (totalBytes > maxBytes && gops.size == 1) {
            val removed = gops.removeFirst()
            videoBytes = (videoBytes - removed.byteSize).coerceAtLeast(0L)
            evictedGopCountInternal++
        }
    }

    private fun trimAudioBefore(cutoffPtsUs: Long) {
        while (audioSamples.isNotEmpty() && audioSamples.first().presentationTimeUs < cutoffPtsUs) {
            val removed = audioSamples.removeFirst()
            audioBytes = (audioBytes - removed.bytes.size.toLong()).coerceAtLeast(0L)
        }
    }

    companion object {
        private const val MICROS_PER_SECOND: Long = 1_000_000L
    }
}
