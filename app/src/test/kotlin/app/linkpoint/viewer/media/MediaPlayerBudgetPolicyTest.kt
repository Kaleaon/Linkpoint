package app.linkpoint.viewer.media

import app.linkpoint.core.DeviceTier
import app.linkpoint.viewer.MemoryBudgetProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaPlayerBudgetPolicyTest {

    private companion object {
        const val MIB: Long = 1024L * 1024L
        const val GIB: Long = 1024L * 1024L * 1024L
    }

    private fun constrainedMemoryProfile(): MemoryBudgetProfile = MemoryBudgetProfile.forDevice(
        maxHeapBytes = 192L * MIB,
        totalDeviceRamBytes = 2L * GIB,
        isLowRamDevice = true,
    )

    private fun standardMemoryProfile(): MemoryBudgetProfile = MemoryBudgetProfile.forDevice(
        maxHeapBytes = 512L * MIB,
        totalDeviceRamBytes = 6L * GIB,
        isLowRamDevice = false,
    )

    private fun highEndMemoryProfile(): MemoryBudgetProfile = MemoryBudgetProfile.forDevice(
        maxHeapBytes = 1024L * MIB,
        totalDeviceRamBytes = 12L * GIB,
        isLowRamDevice = false,
    )

    @Test
    fun `constrained video overlay enforces 8 MiB buffer and 480p 30fps 1_5 Mbps caps`() {
        val budget = MediaPlayerBudgetPolicy.resolve(
            deviceTier = DeviceTier.CONSTRAINED,
            memoryBudgetProfile = constrainedMemoryProfile(),
            role = MediaPlayerRole.VIDEO_OVERLAY,
        )

        assertEquals(DeviceTier.CONSTRAINED, budget.effectiveTier)
        assertEquals(MediaPlayerRole.VIDEO_OVERLAY, budget.role)
        assertEquals(5_000, budget.minBufferMs)
        assertEquals(12_000, budget.maxBufferMs)
        assertEquals(0, budget.backBufferDurationMs)
        assertEquals(8 * MediaPlayerBudgetPolicy.BYTES_PER_MIB, budget.targetBufferBytes)
        assertFalse(budget.prioritizeTimeOverSizeThresholds)
        assertFalse(budget.disableVideoTrack)

        val caps = budget.videoTrackCaps
        assertNotNull(caps)
        assertEquals(854, caps?.maxWidth)
        assertEquals(480, caps?.maxHeight)
        assertEquals(30, caps?.maxFrameRate)
        assertEquals(1_500_000, caps?.maxBitrate)
        assertFalse(caps!!.isUncapped)
    }

    @Test
    fun `constrained audio stream enforces 2 MiB buffer and disables video tracks`() {
        val budget = MediaPlayerBudgetPolicy.resolve(
            deviceTier = DeviceTier.CONSTRAINED,
            memoryBudgetProfile = constrainedMemoryProfile(),
            role = MediaPlayerRole.AUDIO_STREAM,
        )

        assertEquals(DeviceTier.CONSTRAINED, budget.effectiveTier)
        assertEquals(MediaPlayerRole.AUDIO_STREAM, budget.role)
        assertEquals(4_000, budget.minBufferMs)
        assertEquals(10_000, budget.maxBufferMs)
        assertEquals(0, budget.backBufferDurationMs)
        assertEquals(2 * MediaPlayerBudgetPolicy.BYTES_PER_MIB, budget.targetBufferBytes)
        assertFalse(budget.prioritizeTimeOverSizeThresholds)
        assertTrue(budget.disableVideoTrack)
        assertNull(budget.videoTrackCaps)
    }

    @Test
    fun `standard tier enforces 24 MiB 720p60 video and 4 MiB audio caps`() {
        val videoBudget = MediaPlayerBudgetPolicy.resolve(
            deviceTier = DeviceTier.STANDARD,
            memoryBudgetProfile = standardMemoryProfile(),
            role = MediaPlayerRole.VIDEO_OVERLAY,
        )
        assertEquals(DeviceTier.STANDARD, videoBudget.effectiveTier)
        assertEquals(10_000, videoBudget.minBufferMs)
        assertEquals(20_000, videoBudget.maxBufferMs)
        assertEquals(24 * MediaPlayerBudgetPolicy.BYTES_PER_MIB, videoBudget.targetBufferBytes)
        assertFalse(videoBudget.prioritizeTimeOverSizeThresholds)
        assertFalse(videoBudget.disableVideoTrack)
        assertEquals(1280, videoBudget.videoTrackCaps?.maxWidth)
        assertEquals(720, videoBudget.videoTrackCaps?.maxHeight)
        assertEquals(60, videoBudget.videoTrackCaps?.maxFrameRate)
        assertEquals(4_000_000, videoBudget.videoTrackCaps?.maxBitrate)

        val audioBudget = MediaPlayerBudgetPolicy.resolve(
            deviceTier = DeviceTier.STANDARD,
            memoryBudgetProfile = standardMemoryProfile(),
            role = MediaPlayerRole.AUDIO_STREAM,
        )
        assertEquals(DeviceTier.STANDARD, audioBudget.effectiveTier)
        assertEquals(4 * MediaPlayerBudgetPolicy.BYTES_PER_MIB, audioBudget.targetBufferBytes)
        assertFalse(audioBudget.prioritizeTimeOverSizeThresholds)
        assertTrue(audioBudget.disableVideoTrack)
        assertNull(audioBudget.videoTrackCaps)
    }

    @Test
    fun `high end tier preserves uncapped video tracks with 64 MiB video and 8 MiB audio caps`() {
        val videoBudget = MediaPlayerBudgetPolicy.resolve(
            deviceTier = DeviceTier.HIGH_END,
            memoryBudgetProfile = highEndMemoryProfile(),
            role = MediaPlayerRole.VIDEO_OVERLAY,
        )
        assertEquals(DeviceTier.HIGH_END, videoBudget.effectiveTier)
        assertEquals(15_000, videoBudget.minBufferMs)
        assertEquals(30_000, videoBudget.maxBufferMs)
        assertEquals(64 * MediaPlayerBudgetPolicy.BYTES_PER_MIB, videoBudget.targetBufferBytes)
        assertFalse(videoBudget.prioritizeTimeOverSizeThresholds)
        assertFalse(videoBudget.disableVideoTrack)
        assertNotNull(videoBudget.videoTrackCaps)
        assertTrue(videoBudget.videoTrackCaps!!.isUncapped)

        val audioBudget = MediaPlayerBudgetPolicy.resolve(
            deviceTier = DeviceTier.HIGH_END,
            memoryBudgetProfile = highEndMemoryProfile(),
            role = MediaPlayerRole.AUDIO_STREAM,
        )
        assertEquals(DeviceTier.HIGH_END, audioBudget.effectiveTier)
        assertEquals(8 * MediaPlayerBudgetPolicy.BYTES_PER_MIB, audioBudget.targetBufferBytes)
        assertFalse(audioBudget.prioritizeTimeOverSizeThresholds)
        assertTrue(audioBudget.disableVideoTrack)
        assertNull(audioBudget.videoTrackCaps)
    }

    @Test
    fun `constrained memory budget profile clamps higher device tiers to constrained caps`() {
        val lowHeapProfile = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 256L * MIB,
            totalDeviceRamBytes = 6L * GIB,
            isLowRamDevice = false,
        )
        val fourGbProfile = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 512L * MIB,
            totalDeviceRamBytes = 4L * GIB,
            isLowRamDevice = false,
        )
        val lowRamProfile = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 512L * MIB,
            totalDeviceRamBytes = 6L * GIB,
            isLowRamDevice = true,
        )

        for (profile in listOf(lowHeapProfile, fourGbProfile, lowRamProfile)) {
            val resolved = MediaPlayerBudgetPolicy.resolve(
                deviceTier = DeviceTier.HIGH_END,
                memoryBudgetProfile = profile,
                role = MediaPlayerRole.VIDEO_OVERLAY,
            )
            assertEquals(DeviceTier.CONSTRAINED, resolved.effectiveTier)
            assertEquals(8 * MediaPlayerBudgetPolicy.BYTES_PER_MIB, resolved.targetBufferBytes)
            assertEquals(MediaPlayerBudgetPolicy.CONSTRAINED_VIDEO_TRACK_CAPS, resolved.videoTrackCaps)
        }
    }

    @Test
    fun `all tier and role combinations satisfy Media3 DefaultLoadControl invariants`() {
        val profiles = mapOf(
            DeviceTier.CONSTRAINED to constrainedMemoryProfile(),
            DeviceTier.STANDARD to standardMemoryProfile(),
            DeviceTier.HIGH_END to highEndMemoryProfile(),
        )
        for ((tier, profile) in profiles) {
            for (role in MediaPlayerRole.entries) {
                val b = MediaPlayerBudgetPolicy.resolve(tier, profile, role)
                assertTrue("bufferForPlaybackMs >= 0", b.bufferForPlaybackMs >= 0)
                assertTrue("bufferForPlaybackAfterRebufferMs >= 0", b.bufferForPlaybackAfterRebufferMs >= 0)
                assertTrue("minBufferMs >= bufferForPlaybackMs", b.minBufferMs >= b.bufferForPlaybackMs)
                assertTrue(
                    "minBufferMs >= bufferForPlaybackAfterRebufferMs",
                    b.minBufferMs >= b.bufferForPlaybackAfterRebufferMs,
                )
                assertTrue("maxBufferMs >= minBufferMs", b.maxBufferMs >= b.minBufferMs)
                assertTrue("backBufferDurationMs >= 0", b.backBufferDurationMs >= 0)
                assertTrue("targetBufferBytes > 0", b.targetBufferBytes > 0)
                assertFalse("prioritizeTimeOverSizeThresholds must be false", b.prioritizeTimeOverSizeThresholds)
            }
        }
    }
}
