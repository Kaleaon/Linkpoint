package app.linkpoint.viewer.audio

import app.linkpoint.core.model.ConnectionState
import app.linkpoint.viewer.ConnectionNotificationInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
        assertFalse("UiSoundEffect must not contain STEREO_TEST", names.contains("STEREO_TEST"))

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

            SoundController.playStereoPanTest(mutedWorld, scope) { invocations.incrementAndGet() }
            SoundController.playStereoPanTest(soundDisabled, scope) { invocations.incrementAndGet() }
            SoundController.playStereoPanTest(zeroVolume, scope) { invocations.incrementAndGet() }

            Thread.sleep(100L)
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

            SoundController.playStereoPanTest(cfg, scope) { pcm ->
                captured.set(pcm)
                latch.countDown()
            }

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

        assertTrue(
            "sound_test_stereo must render inside local_3d_sounds",
            threeDSection.contains("testTag(\"sound_test_stereo\")"),
        )
        assertTrue(
            "sound_test_stereo must call host.soundController.playStereoPanTest()",
            threeDSection.contains("host.soundController.playStereoPanTest()"),
        )
        assertFalse(
            "sound_test_stereo must not render inside local_ui_sounds",
            uiSection.contains("sound_test_stereo"),
        )
        assertTrue(
            "sound_ui_slider must stay enabled whenever cfg.uiSoundsOn is true",
            uiSection.contains("enabled = cfg.uiSoundsOn") && uiSection.contains("testTag(\"sound_ui_slider\")"),
        )
        assertTrue("sound_test_im must remain in local_ui_sounds", uiSection.contains("testTag(\"sound_test_im\")"))
        assertTrue("sound_test_tp must remain in local_ui_sounds", uiSection.contains("testTag(\"sound_test_tp\")"))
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
        assertTrue("Expected World audio muted in '$content'", content.contains("World audio muted"))
        assertFalse("Music playing should be hidden while world audio is muted", content.contains("Music playing"))

        val serviceSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ViewerService.kt").readText()
        assertTrue(serviceSrc.contains("R.string.service_action_unmute_audio"))
        assertTrue(serviceSrc.contains("R.string.service_action_mute_audio"))
        assertTrue(serviceSrc.contains("ACTION_TOGGLE_MASTER_MUTE"))

        val shellStringsXml = resolveAppFile("src/main/res/values/strings_shell.xml").readText()
        assertTrue(shellStringsXml.contains("""<string name="service_action_unmute_audio">Unmute world audio</string>"""))
        assertTrue(shellStringsXml.contains("""<string name="service_action_mute_audio">Mute world audio</string>"""))
    }
}
