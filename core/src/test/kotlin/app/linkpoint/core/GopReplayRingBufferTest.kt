package app.linkpoint.core

import app.linkpoint.core.scene.GopReplayRingBuffer
import app.linkpoint.core.scene.VideoRecordingPolicy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GopReplayRingBufferTest {

    @Test
    fun dropsVideoSamplesBeforeFirstKeyframeAndStartsSnapshotOnKeyframe() {
        val ring = GopReplayRingBuffer(windowSeconds = 15, maxBytes = VideoRecordingPolicy.FULL_REPLAY_BUFFER_BYTES)

        assertFalse(ring.appendVideo(byteArrayOf(1, 2, 3), presentationTimeUs = 100_000L, flags = 0, isKeyFrame = false))
        assertEquals(0, ring.gopCount)
        assertEquals(0L, ring.totalBytes)

        assertTrue(ring.appendVideo(byteArrayOf(10, 11), presentationTimeUs = 1_000_000L, flags = 1, isKeyFrame = true))
        assertTrue(ring.appendVideo(byteArrayOf(12, 13), presentationTimeUs = 1_033_333L, flags = 0, isKeyFrame = false))
        assertEquals(1, ring.gopCount)

        val snap = ring.snapshotRebased()
        assertFalse(snap.isEmpty)
        assertEquals(2, snap.videoSamples.size)
        assertTrue(snap.videoSamples.first().isKeyFrame)
        assertEquals(0L, snap.videoSamples[0].presentationTimeUs)
        assertEquals(33_333L, snap.videoSamples[1].presentationTimeUs)
    }

    @Test
    fun evictsOnlyCompleteKeyframeBoundedGopsWhenExceedingDurationWindow() {
        val ring = GopReplayRingBuffer(windowSeconds = 10, maxBytes = VideoRecordingPolicy.FULL_REPLAY_BUFFER_BYTES)

        // Append 14 one-second GOPs (1 keyframe + 2 P-frames per GOP) from t = 5s..18s.
        for (sec in 5..18) {
            val baseUs = sec * 1_000_000L
            assertTrue(ring.appendVideo(ByteArray(64) { sec.toByte() }, baseUs, flags = 1, isKeyFrame = true))
            assertTrue(ring.appendVideo(ByteArray(32) { sec.toByte() }, baseUs + 333_000L, flags = 0, isKeyFrame = false))
            assertTrue(ring.appendVideo(ByteArray(32) { sec.toByte() }, baseUs + 666_000L, flags = 0, isKeyFrame = false))
            assertTrue(ring.appendAudio(ByteArray(16) { sec.toByte() }, baseUs + 100_000L, flags = 0))
            assertTrue(ring.appendAudio(ByteArray(16) { sec.toByte() }, baseUs + 500_000L, flags = 0))
        }

        assertTrue("Expected oldest GOPs to be evicted", ring.evictedGopCount > 0)
        assertTrue("Buffered duration must stay within 10s window", ring.bufferedDurationUs <= 10_000_000L)

        val snap = ring.snapshotRebased()
        assertFalse(snap.isEmpty)
        // First sample must be a keyframe and every GOP must remain intact (3 samples per GOP).
        assertTrue(snap.videoSamples.first().isKeyFrame)
        assertEquals(0, snap.videoSamples.size % 3)
        assertEquals(snap.gopCount * 3, snap.videoSamples.size)
        assertEquals(0L, snap.videoSamples.first().presentationTimeUs)

        // Verify monotonic strictly increasing PTS for both video and audio.
        for (i in 1 until snap.videoSamples.size) {
            assertTrue(snap.videoSamples[i].presentationTimeUs > snap.videoSamples[i - 1].presentationTimeUs)
        }
        assertTrue(snap.audioSamples.isNotEmpty())
        assertTrue(snap.audioSamples.first().presentationTimeUs >= 0L)
        for (i in 1 until snap.audioSamples.size) {
            assertTrue(snap.audioSamples[i].presentationTimeUs > snap.audioSamples[i - 1].presentationTimeUs)
        }
        // Oldest retained audio must match oldest retained GOP payload tag.
        val oldestSecByte = snap.videoSamples.first().bytes[0]
        assertEquals(oldestSecByte, snap.audioSamples.first().bytes[0])
    }

    @Test
    fun enforcesByteCeilingByEvictingCompleteGops() {
        val ceiling = 1_000L
        val ring = GopReplayRingBuffer(windowSeconds = 30, maxBytes = ceiling)

        for (sec in 0..9) {
            val baseUs = sec * 1_000_000L
            assertTrue(ring.appendVideo(ByteArray(200) { sec.toByte() }, baseUs, flags = 1, isKeyFrame = true))
            assertTrue(ring.appendVideo(ByteArray(150) { sec.toByte() }, baseUs + 500_000L, flags = 0, isKeyFrame = false))
            assertTrue(ring.appendAudio(ByteArray(50) { sec.toByte() }, baseUs + 250_000L, flags = 0))
            assertTrue("Total bytes (${ring.totalBytes}) must never exceed ceiling ($ceiling)", ring.totalBytes <= ceiling)
        }

        assertTrue(ring.evictedGopCount >= 7)
        val snap = ring.snapshotRebased()
        assertTrue(snap.videoSamples.first().isKeyFrame)
        assertEquals(0, snap.videoSamples.size % 2)
        assertTrue(snap.totalBytes <= ceiling)
    }

    @Test
    fun rebasesVideoAndAudioFromSharedOriginAndPreservesLiveBuffer() {
        val ring = GopReplayRingBuffer(windowSeconds = 15, maxBytes = VideoRecordingPolicy.BALANCED_REPLAY_BUFFER_BYTES)

        val originUs = 42_000_000L
        assertTrue(ring.appendVideo(byteArrayOf(1, 2, 3), originUs, flags = 1, isKeyFrame = true))
        assertTrue(ring.appendAudio(byteArrayOf(9, 8), originUs + 20_000L, flags = 0))
        // Duplicate timestamp must be nudged monotonically (+1us).
        assertTrue(ring.appendVideo(byteArrayOf(4, 5), originUs, flags = 0, isKeyFrame = false))
        assertTrue(ring.appendAudio(byteArrayOf(7, 6), originUs + 20_000L, flags = 0))
        assertTrue(ring.appendVideo(byteArrayOf(6, 7), originUs + 1_000_000L, flags = 1, isKeyFrame = true))

        val snap1 = ring.snapshotRebased()
        assertEquals(3, snap1.videoSamples.size)
        assertEquals(0L, snap1.videoSamples[0].presentationTimeUs)
        assertEquals(1L, snap1.videoSamples[1].presentationTimeUs)
        assertEquals(1_000_000L, snap1.videoSamples[2].presentationTimeUs)

        assertEquals(2, snap1.audioSamples.size)
        assertEquals(20_000L, snap1.audioSamples[0].presentationTimeUs)
        assertEquals(20_001L, snap1.audioSamples[1].presentationTimeUs)
        assertArrayEquals(byteArrayOf(1, 2, 3), snap1.videoSamples[0].bytes)

        // Snapshotting must not clear or alter the live ring buffer.
        assertEquals(2, ring.gopCount)
        assertEquals(1_000L, snap1.durationMs)
    }

    @Test
    fun clampsWindowSecondsToTenThroughThirtyRange() {
        assertEquals(VideoRecordingPolicy.MIN_REPLAY_WINDOW_SECONDS, GopReplayRingBuffer(windowSeconds = 3).windowSeconds)
        assertEquals(VideoRecordingPolicy.MAX_REPLAY_WINDOW_SECONDS, GopReplayRingBuffer(windowSeconds = 90).windowSeconds)
        assertEquals(15, GopReplayRingBuffer(windowSeconds = 15).windowSeconds)
    }

    @Test
    fun snapshotTrailingRebasedSlicesRecentGopsWithoutMutatingRingBuffer() {
        val ring = GopReplayRingBuffer(windowSeconds = 15, maxBytes = VideoRecordingPolicy.FULL_REPLAY_BUFFER_BYTES)

        // Populate 6 GOPs, 1 second each (0s..5.5s), with aligned audio samples.
        for (sec in 0 until 6) {
            val baseUs = sec * 1_000_000L
            assertTrue(ring.appendVideo(byteArrayOf(sec.toByte(), 1), baseUs, flags = 1, isKeyFrame = true))
            assertTrue(ring.appendVideo(byteArrayOf(sec.toByte(), 2), baseUs + 500_000L, flags = 0, isKeyFrame = false))
            assertTrue(ring.appendAudio(byteArrayOf(sec.toByte(), 9), baseUs + 250_000L, flags = 0))
        }

        // Request trailing 2.5 seconds (newest PTS = 5.5s -> cutoff = 3.0s -> starts at GOP 3).
        val trailing = ring.snapshotTrailingRebased(trailingDurationMs = 2_500L)
        assertFalse(trailing.isEmpty)
        assertEquals(3, trailing.gopCount)
        assertEquals(6, trailing.videoSamples.size)
        assertTrue("Trailing slice must start on a keyframe", trailing.videoSamples.first().isKeyFrame)
        assertEquals(3.toByte(), trailing.videoSamples.first().bytes[0])
        assertEquals(0L, trailing.videoSamples.first().presentationTimeUs)
        assertEquals(2_500_000L, trailing.videoSamples.last().presentationTimeUs)
        assertEquals(2_500L, trailing.durationMs)

        // Audio must be aligned to GOP 3 origin (samples from sec 3, 4, 5 only).
        assertEquals(3, trailing.audioSamples.size)
        assertEquals(3.toByte(), trailing.audioSamples.first().bytes[0])
        assertEquals(250_000L, trailing.audioSamples.first().presentationTimeUs)

        // Live ring buffer must remain completely intact (all 6 GOPs).
        assertEquals(6, ring.gopCount)
        assertEquals(6, ring.snapshotRebased().gopCount)
    }

    @Test
    fun snapshotTrailingRebasedReturnsAllAvailableGopsWhenWindowExceedsBufferAndEmptyForZero() {
        val ring = GopReplayRingBuffer(windowSeconds = 15, maxBytes = VideoRecordingPolicy.FULL_REPLAY_BUFFER_BYTES)
        assertTrue(ring.snapshotTrailingRebased(3_000L).isEmpty)

        assertTrue(ring.appendVideo(byteArrayOf(1), 10_000_000L, flags = 1, isKeyFrame = true))
        assertTrue(ring.appendVideo(byteArrayOf(2), 11_000_000L, flags = 0, isKeyFrame = false))

        assertTrue(ring.snapshotTrailingRebased(0L).isEmpty)
        val full = ring.snapshotTrailingRebased(3_000L)
        assertEquals(1, full.gopCount)
        assertEquals(2, full.videoSamples.size)
        assertEquals(0L, full.videoSamples.first().presentationTimeUs)
        assertEquals(1_000_000L, full.videoSamples.last().presentationTimeUs)
    }
}
