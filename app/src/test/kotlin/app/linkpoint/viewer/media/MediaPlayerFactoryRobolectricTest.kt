package app.linkpoint.viewer.media

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.MemoryTrimTier
import app.linkpoint.viewer.MemoryBudgetProfile
import app.linkpoint.viewer.TestLinkpointApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class MediaPlayerFactoryRobolectricTest {

    private companion object {
        const val MIB: Long = 1024L * 1024L
        const val GIB: Long = 1024L * 1024L * 1024L
    }

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `buildTrackSelector disables video tracks for AUDIO_STREAM on every tier`() {
        val registry = ActiveExoPlayerRegistry(runOnMainThread = { it.run() })
        for (tier in DeviceTier.entries) {
            val profile = MemoryBudgetProfile.forDevice(
                maxHeapBytes = 512L * MIB,
                totalDeviceRamBytes = if (tier == DeviceTier.CONSTRAINED) 2L * GIB else 8L * GIB,
                isLowRamDevice = tier == DeviceTier.CONSTRAINED,
            )
            val factory = MediaPlayerFactory(
                deviceTierProvider = { tier },
                memoryBudgetProvider = { profile },
                registry = registry,
            )
            val budget = factory.currentBudget(MediaPlayerRole.AUDIO_STREAM)
            val selector = factory.buildTrackSelector(context, budget)
            assertTrue(
                "VIDEO track must be disabled for AUDIO_STREAM on $tier",
                selector.parameters.disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO),
            )
        }
    }

    @Test
    fun `buildTrackSelector applies constrained, standard, and uncapped high-end video track parameters`() {
        val registry = ActiveExoPlayerRegistry(runOnMainThread = { it.run() })

        val constrainedFactory = MediaPlayerFactory(
            deviceTierProvider = { DeviceTier.CONSTRAINED },
            memoryBudgetProvider = { MemoryBudgetProfile.forDevice(192L * MIB, 2L * GIB, isLowRamDevice = true) },
            registry = registry,
        )
        val constrainedParams = constrainedFactory
            .buildTrackSelector(context, constrainedFactory.currentBudget(MediaPlayerRole.VIDEO_OVERLAY))
            .parameters
        assertFalse(constrainedParams.disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO))
        assertEquals(854, constrainedParams.maxVideoWidth)
        assertEquals(480, constrainedParams.maxVideoHeight)
        assertEquals(30, constrainedParams.maxVideoFrameRate)
        assertEquals(1_500_000, constrainedParams.maxVideoBitrate)

        val standardFactory = MediaPlayerFactory(
            deviceTierProvider = { DeviceTier.STANDARD },
            memoryBudgetProvider = { MemoryBudgetProfile.forDevice(512L * MIB, 6L * GIB) },
            registry = registry,
        )
        val standardParams = standardFactory
            .buildTrackSelector(context, standardFactory.currentBudget(MediaPlayerRole.VIDEO_OVERLAY))
            .parameters
        assertEquals(1280, standardParams.maxVideoWidth)
        assertEquals(720, standardParams.maxVideoHeight)
        assertEquals(60, standardParams.maxVideoFrameRate)
        assertEquals(4_000_000, standardParams.maxVideoBitrate)

        val highEndFactory = MediaPlayerFactory(
            deviceTierProvider = { DeviceTier.HIGH_END },
            memoryBudgetProvider = { MemoryBudgetProfile.forDevice(1024L * MIB, 12L * GIB) },
            registry = registry,
        )
        val highEndParams = highEndFactory
            .buildTrackSelector(context, highEndFactory.currentBudget(MediaPlayerRole.VIDEO_OVERLAY))
            .parameters
        assertEquals(Int.MAX_VALUE, highEndParams.maxVideoWidth)
        assertEquals(Int.MAX_VALUE, highEndParams.maxVideoHeight)
        assertEquals(Int.MAX_VALUE, highEndParams.maxVideoFrameRate)
        assertEquals(Int.MAX_VALUE, highEndParams.maxVideoBitrate)
    }

    @Test
    fun `createPlayer registers in ActiveExoPlayerRegistry, responds to trims, and unregisters cleanly`() {
        val registry = ActiveExoPlayerRegistry(runOnMainThread = { it.run() })
        val factory = MediaPlayerFactory(
            deviceTierProvider = { DeviceTier.HIGH_END },
            memoryBudgetProvider = { MemoryBudgetProfile.forDevice(1024L * MIB, 12L * GIB) },
            registry = registry,
        )
        val player = factory.createPlayer(
            context = context,
            role = MediaPlayerRole.VIDEO_OVERLAY,
            dataSourceFactory = DefaultDataSource.Factory(context),
        )
        try {
            assertEquals(1, registry.activeCount())
            registry.dispatchTrimMemory(MemoryTrimTier.NORMAL)
            registry.dispatchTrimMemory(MemoryTrimTier.AGGRESSIVE)
            assertFalse(player.playWhenReady)
        } finally {
            factory.unregister(player)
            player.release()
        }
        assertEquals(0, registry.activeCount())
    }
}
