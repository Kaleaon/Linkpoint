package app.linkpoint.viewer.audio

import android.media.RingtoneManager
import app.linkpoint.viewer.data.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ManagedAndroidRingtonePlayerTest {

    private class FakeRingtoneHandle(
        private val onPlay: ((FakeRingtoneHandle) -> Unit)? = null,
        private val onStop: ((FakeRingtoneHandle) -> Unit)? = null,
    ) : ManagedAndroidRingtonePlayer.RingtoneHandle {
        override var isPlaying: Boolean = false
        var playCalls: Int = 0
        var stopCalls: Int = 0

        override fun play() {
            playCalls++
            isPlaying = true
            onPlay?.invoke(this)
        }

        override fun stop() {
            stopCalls++
            isPlaying = false
            onStop?.invoke(this)
        }
    }

    @Test
    fun preCreateCancelSkipsFactoryAndReturnsFalse() {
        var factoryCalls = 0
        val player = ManagedAndroidRingtonePlayer { _, _, _ ->
            factoryCalls++
            FakeRingtoneHandle()
        }

        player.stop(1L)

        val started = player.play(
            token = 1L,
            uriString = null,
            ringtoneType = RingtoneManager.TYPE_NOTIFICATION,
            looping = false,
            reuseExistingToken = false,
        )
        assertFalse(started)
        assertEquals(0, factoryCalls)
        assertFalse(player.isPlaying(1L))
    }

    @Test
    fun midCreateCancelStopsCreatedHandleAndReturnsFalse() {
        val createdHandles = mutableListOf<FakeRingtoneHandle>()
        lateinit var player: ManagedAndroidRingtonePlayer
        player = ManagedAndroidRingtonePlayer { _, _, _ ->
            val handle = FakeRingtoneHandle()
            createdHandles += handle
            // Simulate concurrent stop(token) arriving while RingtoneManager.getRingtone() is running.
            player.stop(7L)
            handle
        }

        val started = player.play(
            token = 7L,
            uriString = "content://media/internal/audio/media/7",
            ringtoneType = RingtoneManager.TYPE_NOTIFICATION,
            looping = false,
            reuseExistingToken = false,
        )
        assertFalse(started)
        assertEquals(1, createdHandles.size)
        assertEquals(0, createdHandles.single().playCalls)
        assertEquals(1, createdHandles.single().stopCalls)
        assertFalse(player.isPlaying(7L))
    }

    @Test
    fun playExceptionRollsBackActiveTokenAndRethrows() {
        val handle = FakeRingtoneHandle(
            onPlay = { throw IllegalStateException("AudioTrack failure") },
        )
        val player = ManagedAndroidRingtonePlayer { _, _, _ -> handle }

        val thrown = assertThrows(IllegalStateException::class.java) {
            val _ = player.play(
                token = 11L,
                uriString = null,
                ringtoneType = RingtoneManager.TYPE_NOTIFICATION,
                looping = false,
                reuseExistingToken = false,
            )
        }
        assertEquals("AudioTrack failure", thrown.message)
        assertFalse(player.isPlaying(11L))

        // Stopping after rollback should not touch the rolled-back handle.
        player.stop(11L)
        assertEquals(0, handle.stopCalls)
    }

    @Test
    fun midPlayRemovalStopsHandleAndReturnsFalse() {
        lateinit var player: ManagedAndroidRingtonePlayer
        val handle = FakeRingtoneHandle(
            onPlay = {
                // Simulate concurrent stop(token) removing the token while play() is executing.
                player.stop(19L)
            },
        )
        player = ManagedAndroidRingtonePlayer { _, _, _ -> handle }

        val started = player.play(
            token = 19L,
            uriString = null,
            ringtoneType = RingtoneManager.TYPE_RINGTONE,
            looping = true,
            reuseExistingToken = true,
        )
        assertFalse(started)
        assertEquals(1, handle.playCalls)
        // stop(19L) inside onPlay stops the handle once, and removedDuringPlay calls stop() again as a safety net.
        assertTrue(handle.stopCalls >= 1)
        assertFalse(handle.isPlaying)
        assertFalse(player.isPlaying(19L))
    }

    @Test
    fun reuseExistingTokenSkipsPlayWhenAlreadyPlayingAndReplaysWhenStopped() {
        var factoryCalls = 0
        val handle = FakeRingtoneHandle()
        val player = ManagedAndroidRingtonePlayer { _, _, _ ->
            factoryCalls++
            handle
        }

        assertTrue(
            player.play(
                token = 25L,
                uriString = null,
                ringtoneType = RingtoneManager.TYPE_RINGTONE,
                looping = true,
                reuseExistingToken = true,
            ),
        )
        assertEquals(1, factoryCalls)
        assertEquals(1, handle.playCalls)
        assertTrue(player.isPlaying(25L))

        // Second play for the same active token reuses the handle and skips ringtone.play().
        assertTrue(
            player.play(
                token = 25L,
                uriString = null,
                ringtoneType = RingtoneManager.TYPE_RINGTONE,
                looping = true,
                reuseExistingToken = true,
            ),
        )
        assertEquals(1, factoryCalls)
        assertEquals(1, handle.playCalls)

        // If the existing handle is no longer playing, reuseExistingToken still restarts playback.
        handle.isPlaying = false
        assertTrue(
            player.play(
                token = 25L,
                uriString = null,
                ringtoneType = RingtoneManager.TYPE_RINGTONE,
                looping = true,
                reuseExistingToken = true,
            ),
        )
        assertEquals(1, factoryCalls)
        assertEquals(2, handle.playCalls)
    }

    @Test
    fun canceledTokensEvictOldestBeyondMaxCanceledTokens() {
        val player = ManagedAndroidRingtonePlayer { _, _, _ -> FakeRingtoneHandle() }

        // Cancel MAX_CANCELED_TOKENS + 1 distinct tokens (1..33). Token 1 must be evicted.
        val total = ManagedAndroidRingtonePlayer.MAX_CANCELED_TOKENS + 1
        for (token in 1L..total.toLong()) {
            player.stop(token)
        }

        // Token 1 was evicted, so play(1L) proceeds normally.
        assertTrue(
            player.play(
                token = 1L,
                uriString = null,
                ringtoneType = RingtoneManager.TYPE_NOTIFICATION,
                looping = false,
                reuseExistingToken = false,
            ),
        )
        assertTrue(player.isPlaying(1L))
        player.stop(1L)

        // Tokens 2 and 33 remain in the canceled set, so their play() calls are suppressed.
        assertFalse(
            player.play(
                token = 2L,
                uriString = null,
                ringtoneType = RingtoneManager.TYPE_NOTIFICATION,
                looping = false,
                reuseExistingToken = false,
            ),
        )
        assertFalse(
            player.play(
                token = total.toLong(),
                uriString = null,
                ringtoneType = RingtoneManager.TYPE_NOTIFICATION,
                looping = false,
                reuseExistingToken = false,
            ),
        )
    }

    @Test
    fun silentToneSentinelNeverInvokesFactoryOrPlays() {
        var factoryCalls = 0
        val player = ManagedAndroidRingtonePlayer { _, _, _ ->
            factoryCalls++
            FakeRingtoneHandle()
        }

        assertFalse(
            player.play(
                token = 40L,
                uriString = Prefs.NOTIFICATION_TONE_SILENT,
                ringtoneType = RingtoneManager.TYPE_RINGTONE,
                looping = true,
                reuseExistingToken = true,
            ),
        )
        assertFalse(
            player.play(
                token = 41L,
                uriString = "  ${Prefs.NOTIFICATION_TONE_SILENT.uppercase()}  ",
                ringtoneType = RingtoneManager.TYPE_NOTIFICATION,
                looping = false,
                reuseExistingToken = false,
            ),
        )
        assertEquals(0, factoryCalls)
    }

    @Test
    fun stopInvokesRingtoneStopOutsideBridgeLock() {
        val executor = Executors.newSingleThreadExecutor()
        val crossThreadCheckPassed = AtomicBoolean(false)
        lateinit var player: ManagedAndroidRingtonePlayer
        val handle = FakeRingtoneHandle(
            onStop = {
                // If bridgeLock were held during ringtone.stop(), querying isPlaying from another
                // thread would deadlock until timeout.
                val done = CountDownLatch(1)
                val _ = executor.submit {
                    val _ = player.isPlaying(50L)
                    crossThreadCheckPassed.set(true)
                    done.countDown()
                }
                assertTrue(
                    "ringtone.stop() must execute outside bridgeLock",
                    done.await(5, TimeUnit.SECONDS),
                )
            },
        )
        player = ManagedAndroidRingtonePlayer { _, _, _ -> handle }

        try {
            assertTrue(
                player.play(
                    token = 50L,
                    uriString = null,
                    ringtoneType = RingtoneManager.TYPE_NOTIFICATION,
                    looping = false,
                    reuseExistingToken = false,
                ),
            )
            player.stop(50L)
            assertTrue(crossThreadCheckPassed.get())
            assertEquals(1, handle.stopCalls)
        } finally {
            val _ = executor.shutdownNow()
        }
    }
}
