package app.linkpoint.viewer.audio

import app.linkpoint.core.BackgroundPowerProfile
import app.linkpoint.core.voice.VoiceSessionState
import app.linkpoint.viewer.runAoStandCycleLoop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class SoundControllerPowerProfileTest {
    @Test
    fun soundTickLoopSuspendsInBackgroundWithoutSpatialVoiceAndKeepsVoiceSpatialActiveDuringCall(): Unit = runBlocking {
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fgProfile = BackgroundPowerProfile.FOREGROUND
            val bgProfile = BackgroundPowerProfile.BACKGROUND_PAUSED.copy(backgroundVoiceSpatialTickMs = 35L)
            val powerProfile = MutableStateFlow(fgProfile)
            val voiceState = MutableStateFlow(VoiceSessionState.IDLE)
            val isSpatialChannel = MutableStateFlow(false)

            val fullTicks = AtomicInteger(0)
            val voiceSpatialTicks = AtomicInteger(0)

            val job = sc.launch {
                SoundController.runTickLoop(
                    powerProfile = powerProfile,
                    voiceState = voiceState,
                    isSpatialChannel = isSpatialChannel,
                    foregroundTickMs = 25L,
                    onFullTick = { fullTicks.incrementAndGet() },
                    onVoiceSpatialTick = { voiceSpatialTicks.incrementAndGet() },
                )
            }

            // 1. Foreground: full 3D audio + voice spatial ticks run at foreground cadence.
            delay(110L)
            assertTrue("expected foreground full ticks, got ${fullTicks.get()}", fullTicks.get() >= 2)
            assertEquals(0, voiceSpatialTicks.get())

            // 2. Background pause without spatial voice: zero full ticks and zero voice spatial ticks.
            powerProfile.value = bgProfile
            delay(40L)
            val fullAfterPause = fullTicks.get()
            val voiceAfterPause = voiceSpatialTicks.get()
            delay(160L)
            assertEquals("no 10 Hz full ticks while background-paused", fullAfterPause, fullTicks.get())
            assertEquals("no voice spatial ticks when no spatial voice call is active", voiceAfterPause, voiceSpatialTicks.get())

            // 3. Background pause WITH active spatial voice call: voice spatial ticks run, full 3D ticks stay suspended.
            voiceState.value = VoiceSessionState.CONNECTED
            isSpatialChannel.value = true
            delay(150L)
            assertEquals("full 3D object ticks must stay suspended during background voice call", fullAfterPause, fullTicks.get())
            assertTrue(
                "voice spatial ticks must run during active background spatial voice call, got ${voiceSpatialTicks.get()}",
                voiceSpatialTicks.get() >= 2,
            )

            // 4. Spatial voice call ends while still background-paused: suspends again with zero wakeups.
            voiceState.value = VoiceSessionState.CLOSED
            isSpatialChannel.value = false
            delay(40L)
            val voiceAfterDisconnect = voiceSpatialTicks.get()
            delay(140L)
            assertEquals("voice ticks must stop when spatial call disconnects in background", voiceAfterDisconnect, voiceSpatialTicks.get())
            assertEquals(fullAfterPause, fullTicks.get())

            // 5. Return to foreground: full ticks resume promptly.
            powerProfile.value = fgProfile
            delay(110L)
            assertTrue(
                "full ticks must resume on foreground return (before=$fullAfterPause, after=${fullTicks.get()})",
                fullTicks.get() >= fullAfterPause + 2,
            )

            job.cancel()
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun aoStandCycleLoopPausesDuringBackgroundPauseAndResumesInForeground(): Unit = runBlocking {
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val powerProfile = MutableStateFlow(BackgroundPowerProfile.FOREGROUND)
            val ticks = AtomicInteger(0)

            val job = sc.launch {
                runAoStandCycleLoop(
                    powerProfile = powerProfile,
                    intervalMs = 25L,
                ) {
                    ticks.incrementAndGet()
                }
            }

            delay(110L)
            assertTrue("expected AO ticks in foreground, got ${ticks.get()}", ticks.get() >= 2)

            powerProfile.value = BackgroundPowerProfile.BACKGROUND_PAUSED
            delay(40L)
            val pausedCount = ticks.get()
            delay(150L)
            assertEquals("AO stand-cycling must pause during background pause", pausedCount, ticks.get())

            powerProfile.value = BackgroundPowerProfile.FOREGROUND
            delay(110L)
            assertTrue(
                "AO stand-cycling must resume on foreground return (before=$pausedCount, after=${ticks.get()})",
                ticks.get() >= pausedCount + 2,
            )

            job.cancel()
        } finally {
            sc.cancel()
        }
    }
}
