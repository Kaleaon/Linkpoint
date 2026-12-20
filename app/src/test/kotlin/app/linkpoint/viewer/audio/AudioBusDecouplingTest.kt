package app.linkpoint.viewer.audio

import app.linkpoint.core.BackgroundPowerProfile
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.voice.VoiceSessionState
import app.linkpoint.viewer.ConnectionNotificationInfo
import app.linkpoint.viewer.ViewerService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

class AudioBusDecouplingTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        val nested = File("app/$relativePath")
        if (nested.exists()) return nested
        error("Could not locate $relativePath from ${File(".").absolutePath}")
    }

    @Test
    fun masterMuteSilencesWorldAudioWhileKeepingUiChimesActive() {
        val cfg = AudioSettings(
            masterMuted = true,
            uiSoundsOn = true,
            uiSoundsVolume = 0.7f,
        )
        assertTrue(cfg.effectiveUiOn)
        assertEquals(0.7f, cfg.effectiveUiVolume, 0.0001f)
        assertFalse(cfg.effectiveSoundOn)
        assertEquals(0f, cfg.effectiveSoundVolume, 0.0001f)
        assertFalse(cfg.effectiveMusicOn)
        assertEquals(0f, cfg.effectiveMusicVolume, 0.0001f)
        assertFalse(cfg.effectiveMediaOn)
        assertEquals(0f, cfg.effectiveMediaVolume, 0.0001f)
    }

    @Test
    fun masterVolumeScalesWorldChannelsWithoutAffectingUiVolume() {
        val full = AudioSettings(
            masterMuted = false,
            masterVolume = 1.0f,
            soundOn = true,
            soundVolume = 0.8f,
            musicOn = true,
            musicVolume = 0.6f,
            mediaOn = true,
            mediaVolume = 0.75f,
            uiSoundsOn = true,
            uiSoundsVolume = 0.7f,
        )
        val lowered = full.copy(masterVolume = 0.2f)

        assertEquals(0.8f, full.effectiveSoundVolume, 0.0001f)
        assertEquals(0.6f, full.effectiveMusicVolume, 0.0001f)
        assertEquals(0.75f, full.effectiveMediaVolume, 0.0001f)
        assertEquals(0.7f, full.effectiveUiVolume, 0.0001f)

        assertEquals(0.16f, lowered.effectiveSoundVolume, 0.0001f)
        assertEquals(0.12f, lowered.effectiveMusicVolume, 0.0001f)
        assertEquals(0.15f, lowered.effectiveMediaVolume, 0.0001f)
        assertEquals(0.7f, lowered.effectiveUiVolume, 0.0001f)
    }

    @Test
    fun parcelAdminMusicActionsNeverUnmuteDisabledUiChimes() {
        val initial = AudioSettings(
            masterMuted = true,
            musicOn = false,
            musicVolume = 0.5f,
            uiSoundsOn = false,
            uiSoundsVolume = 0.7f,
        )
        assertFalse(initial.effectiveUiOn)
        assertEquals(0f, initial.effectiveUiVolume, 0.0001f)

        val afterPlay = initial.copy(musicOn = true, masterMuted = false)
        assertTrue(afterPlay.effectiveMusicOn)
        assertFalse(afterPlay.effectiveUiOn)
        assertEquals(0f, afterPlay.effectiveUiVolume, 0.0001f)

        val afterVolume = initial.copy(musicVolume = 0.85f, masterMuted = false)
        assertFalse(afterVolume.effectiveUiOn)
        assertEquals(0f, afterVolume.effectiveUiVolume, 0.0001f)
    }

    @Test
    fun localUiSoundsHasNoStereoTestEntryOrPanSynthesis() {
        val names = UiSoundEffect.entries.map { it.name }
        assertFalse("UiSoundEffect must not contain STEREO_TEST", "STEREO_TEST" in names)

        val src = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/audio/LocalUiSounds.kt").readText()
        assertFalse("LocalUiSounds must not reference STEREO_TEST", src.contains("STEREO_TEST"))
        assertFalse("LocalUiSounds must not contain stereoPanTest", src.contains("stereoPanTest"))
    }

    @Test
    fun soundControllerStereoPanTestIsSilentWhenEffectiveSoundIsOff() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val invocations = AtomicInteger(0)
            val mutedWorld = AudioSettings(masterMuted = true, soundOn = true, soundVolume = 0.8f)
            val soundDisabled = AudioSettings(masterMuted = false, soundOn = false, soundVolume = 0.8f)
            val zeroVolume = AudioSettings(masterMuted = false, soundOn = true, soundVolume = 0.0f)

            assertNull(SoundController.playStereoPanTest(mutedWorld, scope) { val _ = invocations.incrementAndGet() })
            assertNull(SoundController.playStereoPanTest(soundDisabled, scope) { val _ = invocations.incrementAndGet() })
            assertNull(SoundController.playStereoPanTest(zeroVolume, scope) { val _ = invocations.incrementAndGet() })

            // Each call returned null before any launch (the effective-volume gate
            // precedes scope.launch in playStereoPanTest), so no job exists that
            // could invoke playback later; no negative-window sleep is needed.
            assertEquals(0, invocations.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun soundControllerStereoPanTestPlaysLeftToRightSweepOnMediaUsageWhenSoundIsOn() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val latch = CountDownLatch(1)
            val captured = AtomicReference<ShortArray?>()
            val cfg = AudioSettings(masterMuted = false, masterVolume = 1.0f, soundOn = true, soundVolume = 0.8f)

            assertNotNull(
                SoundController.playStereoPanTest(cfg, scope) { pcm ->
                    captured.set(pcm)
                    latch.countDown()
                },
            )

            assertTrue("Expected stereo pan test to invoke playback", latch.await(3, TimeUnit.SECONDS))
            val pcm = captured.get()
            assertNotNull(pcm)
            val frames = pcm!!.size / 2
            assertTrue("Expected non-empty stereo PCM buffer", frames > 1000)

            // Compare left vs right energy in the opening quarter vs closing quarter.
            var startLeftEnergy = 0L
            var startRightEnergy = 0L
            for (i in 0 until frames / 4) {
                startLeftEnergy += abs(pcm[i * 2].toInt())
                startRightEnergy += abs(pcm[i * 2 + 1].toInt())
            }
            var endLeftEnergy = 0L
            var endRightEnergy = 0L
            for (i in (frames * 3 / 4) until frames) {
                endLeftEnergy += abs(pcm[i * 2].toInt())
                endRightEnergy += abs(pcm[i * 2 + 1].toInt())
            }
            assertTrue("Sweep should start weighted to the left channel", startLeftEnergy > startRightEnergy * 3)
            assertTrue("Sweep should end weighted to the right channel", endRightEnergy > endLeftEnergy * 3)
        } finally {
            scope.cancel()
        }

        val controllerSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/audio/SoundController.kt").readText()
        assertTrue(
            "SoundController stereo test must use AudioAttributes.USAGE_MEDIA",
            controllerSrc.contains("AudioAttributes.USAGE_MEDIA"),
        )
        assertFalse(
            "SoundController stereo test must not use USAGE_ASSISTANCE_SONIFICATION",
            controllerSrc.contains("USAGE_ASSISTANCE_SONIFICATION"),
        )
        assertFalse(
            "SoundController stereo test must not use USAGE_GAME",
            controllerSrc.contains("USAGE_GAME"),
        )
    }

    @Test
    fun soundScreenRelocatesStereoTestAndDecouplesUiSlider() {
        val src = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/SoundScreen.kt").readText()
        val threeDSection = src.substringAfter("item(key = \"local_3d_sounds\")")
            .substringBefore("item(key = \"local_ui_sounds\")")
        val uiSection = src.substringAfter("item(key = \"local_ui_sounds\")")
            .substringBefore("item(key = \"parcel_media\")")

        // The stereo test chip lives in SpatialAndRadarControlsSection, which is
        // invoked only from inside local_3d_sounds; follow the extraction instead
        // of requiring the chip inline in the section slice.
        val spatialSection = src.substringAfter("private fun SpatialAndRadarControlsSection(")
            .substringBefore("fun SoundScreen(")
        assertTrue(
            "local_3d_sounds must render SpatialAndRadarControlsSection",
            threeDSection.contains("SpatialAndRadarControlsSection("),
        )
        assertEquals(
            "SpatialAndRadarControlsSection must be invoked exactly once (inside local_3d_sounds)",
            1,
            src.split("SpatialAndRadarControlsSection(").size - 2,
        )
        val missingSpatialMarkers = listOf(
            "testTag(\"sound_test_stereo\")",
            "host.soundController.playStereoPanTest()",
        ).filterNot { spatialSection.contains(it) }
        assertTrue(
            "sound_test_stereo inside local_3d_sounds must render and call playStereoPanTest(); " +
                "missing: $missingSpatialMarkers",
            missingSpatialMarkers.isEmpty(),
        )
        assertFalse(
            "sound_test_stereo must not render inside local_ui_sounds",
            uiSection.contains("sound_test_stereo"),
        )
        val missingUiMarkers = listOf(
            "enabled = cfg.uiSoundsOn",
            "testTag(\"sound_ui_slider\")",
            "testTag(\"sound_test_im\")",
            "testTag(\"sound_test_tp\")",
        ).filterNot { uiSection.contains(it) }
        assertTrue(
            "local_ui_sounds must keep sound_ui_slider enabled on cfg.uiSoundsOn and keep " +
                "sound_test_im/sound_test_tp; missing: $missingUiMarkers",
            missingUiMarkers.isEmpty(),
        )
    }

    @Test
    fun notificationAndServiceLabelsDescribeWorldAudioMute() {
        val mutedInfo = ConnectionNotificationInfo(
            connectionState = ConnectionState.CONNECTED,
            gridName = "Second Life",
            regionName = "Ahern",
            masterMuted = true,
            mediaActive = true,
        )
        val content = mutedInfo.formatContentText()
        assertTrue("Expected World audio muted in '$content'", "World audio muted" in content)
        assertFalse("Music playing should be hidden while world audio is muted", "Music playing" in content)

        assertEquals(
            "app.linkpoint.viewer.action.TOGGLE_MASTER_MUTE",
            ViewerService.ACTION_TOGGLE_MASTER_MUTE,
        )
        val serviceSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ViewerService.kt").readText()
        assertTrue(serviceSrc.contains("R.string.service_action_unmute_audio"))
        assertTrue(serviceSrc.contains("R.string.service_action_mute_audio"))

        val shellStringsXml = resolveAppFile("src/main/res/values/strings_shell.xml").readText()
        assertTrue(shellStringsXml.contains("""<string name="service_action_unmute_audio">Unmute world audio</string>"""))
        assertTrue(shellStringsXml.contains("""<string name="service_action_mute_audio">Mute world audio</string>"""))
    }

    @Test
    fun soundControllerStereoPanTestIsSingleFlightOnRapidCalls() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val activeJob = AtomicReference<Job?>(null)
        val cfg = AudioSettings(masterMuted = false, masterVolume = 1.0f, soundOn = true, soundVolume = 0.8f)
        try {
            val firstStarted = CountDownLatch(1)
            val firstCancelled = CountDownLatch(1)
            val firstGate = CompletableDeferred<Unit>()
            val secondCompleted = CountDownLatch(1)

            val job1 = SoundController.playStereoPanTest(cfg, scope, activeJob) {
                firstStarted.countDown()
                try {
                    firstGate.await()
                } finally {
                    firstCancelled.countDown()
                }
            }
            assertNotNull(job1)
            assertTrue("First stereo pan test should start", firstStarted.await(3, TimeUnit.SECONDS))

            val job2 = SoundController.playStereoPanTest(cfg, scope, activeJob) {
                secondCompleted.countDown()
            }
            assertNotNull(job2)
            assertTrue("Rapid second call must cancel prior stereo pan test", firstCancelled.await(3, TimeUnit.SECONDS))
            assertTrue("Second stereo pan test must complete", secondCompleted.await(3, TimeUnit.SECONDS))
            job1!!.join()
            job2!!.join()
            assertTrue(job1.isCancelled)
            assertNull(activeJob.get())
        } finally {
            scope.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun soundControllerStereoPanTestCancelsOnReleaseAndBackgroundSuspend() {
        val cfg = AudioSettings(masterMuted = false, masterVolume = 1.0f, soundOn = true, soundVolume = 0.8f)

        // 1. Release cancellation stops active playback and clears the tracked job.
        val releaseScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val releaseActiveJob = AtomicReference<Job?>(null)
        try {
            val started = CountDownLatch(1)
            val cleanedUp = CountDownLatch(1)
            val job = SoundController.playStereoPanTest(cfg, releaseScope, releaseActiveJob) {
                started.countDown()
                try {
                    awaitCancellation()
                } finally {
                    cleanedUp.countDown()
                }
            }
            assertNotNull(job)
            assertTrue("Stereo pan test should start", started.await(3, TimeUnit.SECONDS))

            SoundController.cancelStereoPanTest(releaseActiveJob)
            assertTrue("Release cancellation must run cleanup finally block", cleanedUp.await(3, TimeUnit.SECONDS))
            assertNull(releaseActiveJob.get())
        } finally {
            releaseScope.cancel()
        }

        // 2. Background power-profile transition triggers onSuspend cancellation.
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val suspendActiveJob = AtomicReference<Job?>(null)
        val powerProfile = MutableStateFlow(BackgroundPowerProfile.FOREGROUND)
        var suspendCleanedUp = false
        val tickJob = testScope.launch {
            SoundController.runTickLoop(
                powerProfile = powerProfile,
                voiceState = MutableStateFlow(VoiceSessionState.IDLE),
                isSpatialChannel = MutableStateFlow(false),
                onSuspend = { SoundController.cancelStereoPanTest(suspendActiveJob) },
                onFullTick = {},
                onVoiceSpatialTick = {},
            )
        }
        try {
            val job = SoundController.playStereoPanTest(
                cfg = cfg,
                scope = testScope,
                activeJob = suspendActiveJob,
                dispatcher = dispatcher,
            ) {
                try {
                    awaitCancellation()
                } finally {
                    suspendCleanedUp = true
                }
            }
            assertNotNull(job)
            testScope.runCurrent()
            assertTrue(job!!.isActive)
            assertFalse(suspendCleanedUp)

            powerProfile.value = BackgroundPowerProfile.BACKGROUND_PAUSED
            testScope.runCurrent()
            assertTrue("Background suspension must cancel active stereo pan test", suspendCleanedUp)
            assertTrue(job.isCancelled)
            assertNull(suspendActiveJob.get())
        } finally {
            tickJob.cancel()
        }
    }
}
