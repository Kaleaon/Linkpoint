package app.linkpoint.viewer.audio

import app.linkpoint.core.BackgroundPowerProfile
import app.linkpoint.core.audio.Listener
import app.linkpoint.core.audio.SoundAssets
import app.linkpoint.core.audio.SoundBackend
import app.linkpoint.core.audio.SoundEvent
import app.linkpoint.core.audio.SoundScene
import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.mock.ObjectSpec
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Received
import app.linkpoint.core.scene.ObjectSound
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SoundFlags
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.AoAnimEntry
import app.linkpoint.core.tools.AoLocomotionState
import app.linkpoint.core.tools.AoProfile
import app.linkpoint.core.tools.AoRuntimeState
import app.linkpoint.core.tools.AoSet
import app.linkpoint.core.tools.AoSitOverrideMode
import app.linkpoint.core.tools.AoSlot
import app.linkpoint.core.tools.AoSlotConfig
import app.linkpoint.core.voice.VoiceSessionState
import app.linkpoint.viewer.runAoSlotCycleScheduler
import app.linkpoint.viewer.runAoStandCycleScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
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
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun aoStandCycleSchedulerPerformsZeroWakeupsUnlessStandingWithMultipleStandsAndWakesOncePerInterval(): Unit = runTest {
        val stand1 = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Stand 1")
        val stand2 = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Stand 2")
        val twoStandProfile = AoProfile(
            enabled = true,
            activeSetId = "s1",
            sets = listOf(
                AoSet(
                    id = "s1",
                    name = "Daily",
                    slots = mapOf(AoSlot.STAND to listOf(stand1, stand2)),
                    standCycleSeconds = 30,
                ),
            ),
        )
        val oneStandProfile = AoProfile(
            enabled = true,
            activeSetId = "s1",
            sets = listOf(
                AoSet(
                    id = "s1",
                    name = "Single",
                    slots = mapOf(AoSlot.STAND to listOf(stand1)),
                    standCycleSeconds = 30,
                ),
            ),
        )

        val connectionState = MutableStateFlow(ConnectionState.CONNECTED)
        val powerProfile = MutableStateFlow(BackgroundPowerProfile.FOREGROUND)
        val aoProfile = MutableStateFlow(twoStandProfile.copy(enabled = false))
        val locomotion = MutableStateFlow(AoLocomotionState())
        val wakeups = AtomicInteger(0)

        val job = launch {
            runAoStandCycleScheduler(
                connectionState = connectionState,
                powerProfile = powerProfile,
                aoProfile = aoProfile,
                locomotion = locomotion,
            ) {
                wakeups.incrementAndGet()
            }
        }
        runCurrent()

        // 1. Disabled AO -> zero wakeups even after 5 minutes.
        advanceTimeBy(300_000L)
        runCurrent()
        assertEquals("Disabled AO must perform zero wakeups", 0, wakeups.get())

        // 2. Enabled AO with only 1 stand -> zero wakeups.
        aoProfile.value = oneStandProfile
        runCurrent()
        advanceTimeBy(300_000L)
        runCurrent()
        assertEquals("Single-stand AO must perform zero wakeups", 0, wakeups.get())

        // 3. Enabled AO with 2 stands while walking (not standing) -> zero wakeups.
        locomotion.value = AoLocomotionState(forward = 1)
        aoProfile.value = twoStandProfile
        runCurrent()
        advanceTimeBy(300_000L)
        runCurrent()
        assertEquals("Walking avatar must perform zero stand-cycle wakeups", 0, wakeups.get())

        // 4. Standing with 2 stands in foreground -> wakes exactly once per 30s standCycleSeconds interval.
        locomotion.value = AoLocomotionState()
        runCurrent()
        advanceTimeBy(29_999L)
        runCurrent()
        assertEquals("Must not wake before standCycleSeconds deadline", 0, wakeups.get())

        advanceTimeBy(1L)
        runCurrent()
        assertEquals("Must wake exactly once at first 30s deadline", 1, wakeups.get())

        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals("Must wake exactly once per 30s interval (3 total after 90s)", 3, wakeups.get())

        // 5. Background pause -> zero additional wakeups.
        powerProfile.value = BackgroundPowerProfile.BACKGROUND_PAUSED
        runCurrent()
        advanceTimeBy(300_000L)
        runCurrent()
        assertEquals("Background pause must suppress all wakeups", 3, wakeups.get())

        // 6. Return to foreground -> wakes again after exact 30s interval.
        powerProfile.value = BackgroundPowerProfile.FOREGROUND
        runCurrent()
        advanceTimeBy(30_000L)
        runCurrent()
        assertEquals("Foreground return must resume exact standCycleSeconds wakeups", 4, wakeups.get())

        job.cancel()
    }

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun aoStandCycleSchedulerPerformsZeroWakeupsWhileYieldedToHudAoAndResumesWhenCleared(): Unit = runTest {
        val stand1 = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Stand 1")
        val stand2 = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Stand 2")
        val twoStandProfile = AoProfile(
            enabled = true,
            activeSetId = "s1",
            sets = listOf(
                AoSet(
                    id = "s1",
                    name = "Daily",
                    slots = mapOf(AoSlot.STAND to listOf(stand1, stand2)),
                    standCycleSeconds = 30,
                    yieldToHudAo = true,
                ),
            ),
        )

        val connectionState = MutableStateFlow(ConnectionState.CONNECTED)
        val powerProfile = MutableStateFlow(BackgroundPowerProfile.FOREGROUND)
        val aoProfile = MutableStateFlow(twoStandProfile)
        val locomotion = MutableStateFlow(AoLocomotionState())
        val aoRuntime = MutableStateFlow(
            AoRuntimeState(
                enabled = true,
                hudAoConflictDetected = true,
                hudAoConflictSourceName = "Firestorm HUD AO",
                yieldedToHudAo = true,
            ),
        )
        var simulatedRemainingMs = 0L
        val wakeups = AtomicInteger(0)

        val job = launch {
            runAoStandCycleScheduler(
                connectionState = connectionState,
                powerProfile = powerProfile,
                aoProfile = aoProfile,
                locomotion = locomotion,
                aoRuntime = aoRuntime,
                remainingDelayMs = { simulatedRemainingMs },
            ) {
                wakeups.incrementAndGet()
            }
        }
        runCurrent()

        // 1. While yieldedToHudAo is true and remainingStandCycleMs returns 0L, zero wakeups must occur.
        advanceTimeBy(300_000L)
        runCurrent()
        assertEquals("Yielded HUD AO must perform zero wakeups even when remainingDelayMs is 0L", 0, wakeups.get())

        // 2. When HUD conflict clears, stand cycling resumes cleanly on the next cycle interval.
        simulatedRemainingMs = 30_000L
        aoRuntime.value = aoRuntime.value.copy(
            hudAoConflictDetected = false,
            hudAoConflictSourceName = null,
            yieldedToHudAo = false,
        )
        runCurrent()
        advanceTimeBy(29_999L)
        runCurrent()
        assertEquals("Must not wake before standCycleSeconds deadline after resuming", 0, wakeups.get())

        advanceTimeBy(1L)
        runCurrent()
        assertEquals("Must wake once at 30s deadline after HUD yield clears", 1, wakeups.get())

        // 3. Re-entering HUD yield with remainingDelayMs = 0L cancels the loop immediately with zero wakeups.
        simulatedRemainingMs = 0L
        aoRuntime.value = aoRuntime.value.copy(
            hudAoConflictDetected = true,
            hudAoConflictSourceName = "Firestorm HUD AO",
            yieldedToHudAo = true,
        )
        runCurrent()
        advanceTimeBy(300_000L)
        runCurrent()
        assertEquals("Re-entering HUD yield must immediately suppress all wakeups", 1, wakeups.get())

        job.cancel()
    }

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun aoSlotCycleSchedulerWakesForEnabledNonStandSlotsAndSuppressesMouselookAndDisabledCycle(): Unit = runTest {
        val stand1 = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Stand 1")
        val stand2 = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Stand 2")
        val sit1 = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Sit 1")
        val sit2 = AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "Sit 2")
        val baseSet = AoSet(
            id = "s1",
            name = "Casual",
            slots = mapOf(
                AoSlot.STAND to listOf(stand1, stand2),
                AoSlot.SIT to listOf(sit1, sit2),
            ),
            mouselookStandDisable = true,
            sitOverrideMode = AoSitOverrideMode.SMART,
        ).withSlotConfig(AoSlot.SIT, AoSlotConfig(cycleEnabled = true, randomize = false, cycleSeconds = 20))

        val connectionState = MutableStateFlow(ConnectionState.CONNECTED)
        val powerProfile = MutableStateFlow(BackgroundPowerProfile.FOREGROUND)
        val aoProfile = MutableStateFlow(AoProfile(enabled = true, activeSetId = "s1", sets = listOf(baseSet)))
        val locomotion = MutableStateFlow(AoLocomotionState(isSeated = true))
        val aoRuntime = MutableStateFlow(AoRuntimeState(enabled = true, detectedSlot = AoSlot.SIT))
        val mouselookActive = MutableStateFlow(false)
        val wakeups = AtomicInteger(0)

        val job = launch {
            runAoSlotCycleScheduler(
                connectionState = connectionState,
                powerProfile = powerProfile,
                aoProfile = aoProfile,
                locomotion = locomotion,
                aoRuntime = aoRuntime,
                mouselookActive = mouselookActive,
            ) {
                wakeups.incrementAndGet()
            }
        }
        runCurrent()

        // 1. Seated with SIT cycling enabled (20s) -> wakes at 20s
        advanceTimeBy(19_999L)
        runCurrent()
        assertEquals(0, wakeups.get())
        advanceTimeBy(1L)
        runCurrent()
        assertEquals("SIT slot with cycleEnabled=true must wake at 20s", 1, wakeups.get())

        // 2. Smart Sit yielded to furniture -> zero wakeups
        aoRuntime.value = aoRuntime.value.copy(yieldedToFurnitureSit = true)
        runCurrent()
        advanceTimeBy(120_000L)
        runCurrent()
        assertEquals("Smart Sit yielded must perform zero wakeups", 1, wakeups.get())

        // 3. Standing in Mouselook (via host mouselookActive flow) with mouselookStandDisable=true -> zero wakeups
        aoRuntime.value = AoRuntimeState(enabled = true, detectedSlot = AoSlot.STAND, mouselookSuppressed = true)
        locomotion.value = AoLocomotionState(isMouselook = false)
        mouselookActive.value = true
        runCurrent()
        advanceTimeBy(120_000L)
        runCurrent()
        assertEquals("Mouselook-suppressed Stand must perform zero wakeups", 1, wakeups.get())

        // 3b. Leaving Mouselook resumes STAND cycling (default 30s)
        aoRuntime.value = AoRuntimeState(enabled = true, detectedSlot = AoSlot.STAND, mouselookSuppressed = false)
        mouselookActive.value = false
        runCurrent()
        advanceTimeBy(30_000L)
        runCurrent()
        assertEquals("Leaving Mouselook must resume STAND cycling", 2, wakeups.get())

        // 4. Disabling cycling on SIT -> zero wakeups even when seated and not yielded
        aoProfile.value = AoProfile(
            enabled = true,
            activeSetId = "s1",
            sets = listOf(baseSet.withSlotConfig(AoSlot.SIT, AoSlotConfig(cycleEnabled = false, randomize = false, cycleSeconds = 20))),
        )
        aoRuntime.value = AoRuntimeState(enabled = true, detectedSlot = AoSlot.SIT, yieldedToFurnitureSit = false)
        locomotion.value = AoLocomotionState(isSeated = true)
        runCurrent()
        advanceTimeBy(120_000L)
        runCurrent()
        assertEquals("Slot with cycleEnabled=false must perform zero wakeups", 2, wakeups.get())

        job.cancel()
    }

    @Test
    fun soundTickLoopSuspendsSceneAndBackendOnBackgroundPauseAndResumesOnForeground(): Unit = runBlocking {
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fgProfile = BackgroundPowerProfile.FOREGROUND
            val bgProfile = BackgroundPowerProfile.BACKGROUND_PAUSED.copy(backgroundVoiceSpatialTickMs = 35L)
            val powerProfile = MutableStateFlow(fgProfile)
            val voiceState = MutableStateFlow(VoiceSessionState.IDLE)
            val isSpatialChannel = MutableStateFlow(false)

            val events = CopyOnWriteArrayList<String>()
            val suspendCalls = AtomicInteger(0)
            val resumeCalls = AtomicInteger(0)
            val backendSuspendCalls = AtomicInteger(0)
            val backendResumeCalls = AtomicInteger(0)
            val voiceSpatialTicks = AtomicInteger(0)
            val playing = MutableStateFlow(0)
            val activeSources = MutableStateFlow<List<app.linkpoint.core.audio.ActiveSoundInfo>>(emptyList())

            val fakeBackend = object : SoundBackend {
                val played = CopyOnWriteArrayList<UUID>()
                val stopped = CopyOnWriteArrayList<Int>()
                override fun play(channel: Int, soundId: UUID, loop: Boolean, left: Float, right: Float) {
                    played += soundId
                }
                override fun setVolume(channel: Int, left: Float, right: Float) = Unit
                override fun stop(channel: Int) {
                    stopped += channel
                }
                override fun suspend() {
                    backendSuspendCalls.incrementAndGet()
                    events += "backend.suspend"
                }
                override fun resume() {
                    backendResumeCalls.incrementAndGet()
                    events += "backend.resume"
                }
            }
            val requestedAssets = CopyOnWriteArrayList<UUID>()
            val readyAssets = HashSet<UUID>()
            val fakeAssets = object : SoundAssets {
                override fun request(soundId: UUID) {
                    requestedAssets += soundId
                }
                override fun isReady(soundId: UUID): Boolean = soundId in readyAssets
            }

            val loopSoundId = UUID.randomUUID()
            val attachedSoundId = UUID.randomUUID()
            readyAssets += loopSoundId
            readyAssets += attachedSoundId

            val world = SceneStore()
            world.process(
                Received(
                    Msg.ObjectUpdate,
                    ObjectPackets.full(
                        ObjectSpec(
                            1,
                            position = Vec3(102f, 100f, 30f),
                            sound = ObjectSound(loopSoundId, 1f, SoundFlags.LOOP, 0f),
                        ),
                    ),
                ),
            )
            world.process(
                Received(
                    Msg.ObjectUpdate,
                    ObjectPackets.full(ObjectSpec(2, position = Vec3(103f, 100f, 30f))),
                ),
            )
            val attachedObjId = world.get(2)!!.fullId!!
            val scene = SoundScene(fakeBackend, fakeAssets)
            scene.onEvent(SoundEvent.Attached(attachedSoundId, attachedObjId, 0.9f, SoundFlags.LOOP))
            val listener = Listener(Vec3(100f, 100f, 30f), Vec3(1f, 0f, 0f))

            val job = sc.launch {
                SoundController.runTickLoop(
                    powerProfile = powerProfile,
                    voiceState = voiceState,
                    isSpatialChannel = isSpatialChannel,
                    foregroundTickMs = 25L,
                    onSuspend = {
                        suspendCalls.incrementAndGet()
                        events += "scene.pause"
                        scene.pause()
                        fakeBackend.suspend()
                        playing.value = 0
                        activeSources.value = emptyList()
                    },
                    onResume = {
                        resumeCalls.incrementAndGet()
                        fakeBackend.resume()
                        events += "scene.resume"
                        scene.resume()
                    },
                    onFullTick = {
                        scene.tick(listener, world)
                        playing.value = scene.activeChannels
                        activeSources.value = scene.activeSources
                    },
                    onVoiceSpatialTick = {
                        voiceSpatialTicks.incrementAndGet()
                    },
                )
            }

            // 1. Foreground: looping object + attached sound start playing.
            delay(100L)
            assertEquals(2, playing.value)
            assertEquals(2, activeSources.value.size)
            assertEquals(0, suspendCalls.get())
            assertEquals(0, resumeCalls.get())

            // 2. Background pause: stops active channels, suspends backend, resets playing/activeSources.
            requestedAssets.clear()
            fakeBackend.played.clear()
            powerProfile.value = bgProfile
            delay(80L)
            assertEquals(1, suspendCalls.get())
            assertEquals(1, backendSuspendCalls.get())
            assertEquals(0, playing.value)
            assertTrue(activeSources.value.isEmpty())
            assertEquals(0, scene.activeChannels)
            assertTrue("active channels must be stopped on suspend", fakeBackend.stopped.size >= 2)

            // 3. While background-paused, incoming 3D sound events emit zero asset requests.
            scene.onEvent(SoundEvent.Trigger(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), Vec3(101f, 100f, 30f), 1f))
            scene.onEvent(SoundEvent.Preload(listOf(UUID.randomUUID())))
            assertTrue("no asset fetches during background pause", requestedAssets.isEmpty())

            // 4. Spatial voice call connects in background: voice ticks run without re-invoking suspend/resume.
            voiceState.value = VoiceSessionState.CONNECTED
            isSpatialChannel.value = true
            delay(130L)
            assertTrue("voice spatial ticks must remain active in background", voiceSpatialTicks.get() >= 2)
            assertEquals(1, suspendCalls.get())
            assertEquals(0, resumeCalls.get())
            assertEquals(0, playing.value)

            // 5. Return to foreground: backend and scene resume, and looping object + attached sounds restore.
            voiceState.value = VoiceSessionState.CLOSED
            isSpatialChannel.value = false
            powerProfile.value = fgProfile
            delay(110L)
            assertEquals(1, resumeCalls.get())
            assertEquals(1, backendResumeCalls.get())
            assertEquals(2, playing.value)
            assertEquals(2, activeSources.value.size)
            assertEquals(setOf(loopSoundId, attachedSoundId), fakeBackend.played.toSet())
            assertEquals(
                listOf("scene.pause", "backend.suspend", "backend.resume", "scene.resume"),
                events.toList(),
            )

            job.cancel()
        } finally {
            sc.cancel()
        }
    }
}
