package app.linkpoint.viewer.media

import android.os.Handler
import android.os.Looper
import app.linkpoint.core.MemoryTrimTier

/**
 * Lightweight handle representing an active Media3 `ExoPlayer` managed by [ActiveExoPlayerRegistry].
 * All mutating methods are invoked on the Android main thread.
 */
internal interface ManagedExoPlayer {
    val role: MediaPlayerRole
    val isPrimaryAudio: Boolean
    val isAlive: Boolean
    val isPlaying: Boolean

    fun applyVideoTrackCaps(caps: VideoTrackCaps)

    fun pauseAndClearBuffers()

    fun stopPlayback()

    fun releaseForCacheReset()

    fun matchesPlayer(player: Any): Boolean = false
}

/**
 * Thread-safe registry of active Media3 `ExoPlayer` instances owned by `ViewerHost`.
 *
 * All player and `DefaultTrackSelector` mutations triggered by [dispatchTrimMemory] are marshaled
 * onto the Android main thread to satisfy Media3's single-thread contract.
 */
internal class ActiveExoPlayerRegistry(
    private val runOnMainThread: (Runnable) -> Unit = ::defaultRunOnMainThread,
) {
    private val lock = Any()
    private val entries = ArrayList<ManagedExoPlayer>()

    fun register(entry: ManagedExoPlayer) {
        synchronized(lock) {
            pruneDeadLocked()
            if (entries.none { it === entry }) {
                val _ = entries.add(entry)
            }
        }
    }

    fun unregister(entry: ManagedExoPlayer) {
        synchronized(lock) {
            val _ = entries.removeAll { it === entry || !it.isAlive }
        }
    }

    fun unregisterPlayer(player: Any) {
        synchronized(lock) {
            val _ = entries.removeAll { !it.isAlive || it.matchesPlayer(player) }
        }
    }

    internal fun consumeRegisteredPlayer(player: Any): Boolean = synchronized(lock) {
        val removed = entries.removeAll { it.matchesPlayer(player) }
        pruneDeadLocked()
        removed
    }

    /**
     * Stops, clears media items, releases, and unregisters all active [MediaPlayerRole.VIDEO_OVERLAY]
     * players synchronously on the current (Android main) thread before a streaming cache reset.
     */
    fun releaseVideoOverlaysForCacheReset() {
        val toRelease = synchronized(lock) {
            pruneDeadLocked()
            val overlays = entries.filter { it.role == MediaPlayerRole.VIDEO_OVERLAY }
            if (overlays.isNotEmpty()) {
                val _ = entries.removeAll { it.role == MediaPlayerRole.VIDEO_OVERLAY }
            }
            overlays
        }
        for (entry in toRelease) {
            val _ = runCatching { entry.releaseForCacheReset() }
        }
    }

    fun activeCount(): Int = synchronized(lock) {
        pruneDeadLocked()
        entries.size
    }

    fun dispatchTrimMemory(tier: MemoryTrimTier) {
        if (tier == MemoryTrimTier.MODERATE) return
        val hasActive = synchronized(lock) {
            pruneDeadLocked()
            entries.isNotEmpty()
        }
        if (!hasActive) return

        runOnMainThread(
            Runnable {
                val snapshot = synchronized(lock) {
                    pruneDeadLocked()
                    entries.toList()
                }
                if (snapshot.isEmpty()) return@Runnable
                when (tier) {
                    MemoryTrimTier.MODERATE -> Unit

                    MemoryTrimTier.NORMAL -> {
                        for (entry in snapshot) {
                            if (!entry.isAlive) continue
                            if (entry.role == MediaPlayerRole.VIDEO_OVERLAY) {
                                val _ = runCatching {
                                    entry.applyVideoTrackCaps(MediaPlayerBudgetPolicy.CONSTRAINED_VIDEO_TRACK_CAPS)
                                }
                            }
                        }
                    }

                    MemoryTrimTier.AGGRESSIVE -> {
                        var keptPrimaryAudio = false
                        for (entry in snapshot) {
                            if (!entry.isAlive) continue
                            when (entry.role) {
                                MediaPlayerRole.VIDEO_OVERLAY -> {
                                    val _ = runCatching {
                                        entry.applyVideoTrackCaps(MediaPlayerBudgetPolicy.CONSTRAINED_VIDEO_TRACK_CAPS)
                                    }
                                    val _ = runCatching {
                                        entry.pauseAndClearBuffers()
                                    }
                                }

                                MediaPlayerRole.AUDIO_STREAM -> {
                                    val playing = runCatching { entry.isPlaying }.getOrDefault(false)
                                    if (entry.isPrimaryAudio && playing && !keptPrimaryAudio) {
                                        keptPrimaryAudio = true
                                    } else {
                                        val _ = runCatching { entry.stopPlayback() }
                                    }
                                }
                            }
                        }
                    }
                }
            },
        )
    }

    private fun pruneDeadLocked() {
        val _ = entries.removeAll { !it.isAlive }
    }

    private companion object {
        fun defaultRunOnMainThread(runnable: Runnable) {
            val mainLooper = Looper.getMainLooper()
            if (mainLooper == null || Looper.myLooper() === mainLooper) {
                runnable.run()
            } else {
                val _ = Handler(mainLooper).post(runnable)
            }
        }
    }
}
