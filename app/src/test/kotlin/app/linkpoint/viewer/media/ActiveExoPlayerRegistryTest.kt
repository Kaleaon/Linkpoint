package app.linkpoint.viewer.media

import app.linkpoint.core.MemoryTrimTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveExoPlayerRegistryTest {

    private class FakeManagedExoPlayer(
        override val role: MediaPlayerRole,
        override val isPrimaryAudio: Boolean = false,
        override var isAlive: Boolean = true,
        override var isPlaying: Boolean = true,
        private val token: Any = Any(),
    ) : ManagedExoPlayer {
        val appliedCaps = ArrayList<VideoTrackCaps>()
        var pauseAndClearCount = 0
        var stopCount = 0
        var releaseForCacheResetCount = 0

        override fun applyVideoTrackCaps(caps: VideoTrackCaps) {
            val _ = appliedCaps.add(caps)
        }

        override fun pauseAndClearBuffers() {
            pauseAndClearCount++
            isPlaying = false
        }

        override fun stopPlayback() {
            stopCount++
            isPlaying = false
        }

        override fun releaseForCacheReset() {
            releaseForCacheResetCount++
            isPlaying = false
            isAlive = false
        }

        override fun matchesPlayer(player: Any): Boolean = player === token
    }

    @Test
    fun `register and unregister track active players and prune dead entries`() {
        val registry = ActiveExoPlayerRegistry(runOnMainThread = { it.run() })
        val tokenA = Any()
        val video = FakeManagedExoPlayer(role = MediaPlayerRole.VIDEO_OVERLAY, token = tokenA)
        val audio = FakeManagedExoPlayer(role = MediaPlayerRole.AUDIO_STREAM, isPrimaryAudio = true)

        assertEquals(0, registry.activeCount())
        registry.register(video)
        registry.register(video) // duplicate ignored
        registry.register(audio)
        assertEquals(2, registry.activeCount())

        registry.unregisterPlayer(tokenA)
        assertEquals(1, registry.activeCount())

        audio.isAlive = false
        assertEquals(0, registry.activeCount())
    }

    @Test
    fun `trim dispatches through main thread executor and skips empty or moderate trims`() {
        val queued = ArrayList<Runnable>()
        val registry = ActiveExoPlayerRegistry(runOnMainThread = { val _ = queued.add(it) })
        val video = FakeManagedExoPlayer(role = MediaPlayerRole.VIDEO_OVERLAY)

        // Empty registry does not enqueue work.
        registry.dispatchTrimMemory(MemoryTrimTier.NORMAL)
        assertTrue(queued.isEmpty())

        registry.register(video)

        // MODERATE is a no-op for ExoPlayer.
        registry.dispatchTrimMemory(MemoryTrimTier.MODERATE)
        assertTrue(queued.isEmpty())

        // NORMAL enqueues work onto main thread executor and does not mutate until executed.
        registry.dispatchTrimMemory(MemoryTrimTier.NORMAL)
        assertEquals(1, queued.size)
        assertTrue(video.appliedCaps.isEmpty())

        queued.removeAt(0).run()
        assertEquals(listOf(MediaPlayerBudgetPolicy.CONSTRAINED_VIDEO_TRACK_CAPS), video.appliedCaps)
    }

    @Test
    fun `normal trim downgrades video overlays to constrained caps without pausing or stopping audio`() {
        val registry = ActiveExoPlayerRegistry(runOnMainThread = { it.run() })
        val video = FakeManagedExoPlayer(role = MediaPlayerRole.VIDEO_OVERLAY, isPlaying = true)
        val primaryAudio = FakeManagedExoPlayer(
            role = MediaPlayerRole.AUDIO_STREAM,
            isPrimaryAudio = true,
            isPlaying = true,
        )
        val secondaryAudio = FakeManagedExoPlayer(
            role = MediaPlayerRole.AUDIO_STREAM,
            isPrimaryAudio = false,
            isPlaying = false,
        )
        registry.register(video)
        registry.register(primaryAudio)
        registry.register(secondaryAudio)

        registry.dispatchTrimMemory(MemoryTrimTier.NORMAL)

        assertEquals(listOf(MediaPlayerBudgetPolicy.CONSTRAINED_VIDEO_TRACK_CAPS), video.appliedCaps)
        assertEquals(0, video.pauseAndClearCount)
        assertEquals(0, video.stopCount)
        assertTrue(primaryAudio.appliedCaps.isEmpty())
        assertEquals(0, primaryAudio.stopCount)
        assertEquals(0, secondaryAudio.stopCount)
    }

    @Test
    fun `aggressive trim pauses and clears video overlays and stops idle or secondary audio players`() {
        val registry = ActiveExoPlayerRegistry(runOnMainThread = { it.run() })
        val video = FakeManagedExoPlayer(role = MediaPlayerRole.VIDEO_OVERLAY, isPlaying = true)
        val playingPrimaryAudio = FakeManagedExoPlayer(
            role = MediaPlayerRole.AUDIO_STREAM,
            isPrimaryAudio = true,
            isPlaying = true,
        )
        val idlePrimaryAudio = FakeManagedExoPlayer(
            role = MediaPlayerRole.AUDIO_STREAM,
            isPrimaryAudio = true,
            isPlaying = false,
        )
        val playingSecondaryAudio = FakeManagedExoPlayer(
            role = MediaPlayerRole.AUDIO_STREAM,
            isPrimaryAudio = false,
            isPlaying = true,
        )

        registry.register(video)
        registry.register(playingPrimaryAudio)
        registry.register(idlePrimaryAudio)
        registry.register(playingSecondaryAudio)

        registry.dispatchTrimMemory(MemoryTrimTier.AGGRESSIVE)

        assertEquals(listOf(MediaPlayerBudgetPolicy.CONSTRAINED_VIDEO_TRACK_CAPS), video.appliedCaps)
        assertEquals(1, video.pauseAndClearCount)
        assertEquals(0, playingPrimaryAudio.stopCount)
        assertEquals(1, idlePrimaryAudio.stopCount)
        assertEquals(1, playingSecondaryAudio.stopCount)
    }

    @Test
    fun `unregistering before queued main thread trim runs skips the released player`() {
        val queued = ArrayList<Runnable>()
        val registry = ActiveExoPlayerRegistry(runOnMainThread = { val _ = queued.add(it) })
        val video = FakeManagedExoPlayer(role = MediaPlayerRole.VIDEO_OVERLAY)
        registry.register(video)

        registry.dispatchTrimMemory(MemoryTrimTier.AGGRESSIVE)
        assertEquals(1, queued.size)

        registry.unregister(video)
        queued.removeAt(0).run()

        assertEquals(0, video.pauseAndClearCount)
        assertTrue(video.appliedCaps.isEmpty())
    }

    @Test
    fun `releaseVideoOverlaysForCacheReset releases and unregisters overlays idempotently while keeping audio players`() {
        val registry = ActiveExoPlayerRegistry(runOnMainThread = { it.run() })
        val videoA = FakeManagedExoPlayer(role = MediaPlayerRole.VIDEO_OVERLAY, isPlaying = true)
        val videoB = FakeManagedExoPlayer(role = MediaPlayerRole.VIDEO_OVERLAY, isPlaying = false)
        val audio = FakeManagedExoPlayer(role = MediaPlayerRole.AUDIO_STREAM, isPrimaryAudio = true, isPlaying = true)

        registry.register(videoA)
        registry.register(videoB)
        registry.register(audio)
        assertEquals(3, registry.activeCount())

        registry.releaseVideoOverlaysForCacheReset()

        assertEquals(1, videoA.releaseForCacheResetCount)
        assertEquals(1, videoB.releaseForCacheResetCount)
        assertEquals(0, audio.releaseForCacheResetCount)
        assertEquals(1, registry.activeCount())

        // Calling a second time is idempotent and does not re-release already removed overlays.
        registry.releaseVideoOverlaysForCacheReset()
        assertEquals(1, videoA.releaseForCacheResetCount)
        assertEquals(1, videoB.releaseForCacheResetCount)
        assertEquals(0, audio.releaseForCacheResetCount)
        assertEquals(1, registry.activeCount())
    }
}
