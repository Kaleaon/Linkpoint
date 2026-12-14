package app.linkpoint.viewer.ui.components

import app.linkpoint.viewer.audio.AudioSettings
import app.linkpoint.viewer.audio.LocalUiSounds
import app.linkpoint.viewer.audio.UiInteractionRateLimiter
import app.linkpoint.viewer.audio.UiSoundEffect
import app.linkpoint.viewer.theme.NavChrome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LinkpointUiAudioTest {

    @Test
    fun all21NavChromePacksMapToExpectedFourTonalProfiles() {
        assertEquals(21, NavChrome.entries.size)

        val expected = mapOf(
            // Retro Console
            NavChrome.PIP_BOY to UiAudioProfile.RETRO_CONSOLE,
            NavChrome.BOTTOM_TERMINAL to UiAudioProfile.RETRO_CONSOLE,
            NavChrome.WINAMP_CLASSIC to UiAudioProfile.RETRO_CONSOLE,
            NavChrome.WIN95_CLASSIC to UiAudioProfile.RETRO_CONSOLE,
            // Tactical Sci-Fi
            NavChrome.LCARS_SPLIT_FRAME to UiAudioProfile.TACTICAL_SCIFI,
            NavChrome.STARGATE_COMMAND to UiAudioProfile.TACTICAL_SCIFI,
            NavChrome.ORBITAL_HUD to UiAudioProfile.TACTICAL_SCIFI,
            NavChrome.CYBERPUNK to UiAudioProfile.TACTICAL_SCIFI,
            // Glass & Aqua
            NavChrome.LIQUID_GLASS to UiAudioProfile.GLASS_AND_AQUA,
            NavChrome.FRUTIGER_AERO to UiAudioProfile.GLASS_AND_AQUA,
            NavChrome.MAC_AQUA to UiAudioProfile.GLASS_AND_AQUA,
            NavChrome.PSP_XMB to UiAudioProfile.GLASS_AND_AQUA,
            NavChrome.BOTTOM_DOCK to UiAudioProfile.GLASS_AND_AQUA,
            NavChrome.SKEUOMORPH to UiAudioProfile.GLASS_AND_AQUA,
            NavChrome.M3_EXPRESSIVE to UiAudioProfile.GLASS_AND_AQUA,
            // Minimal Editorial
            NavChrome.SWISS_GRID to UiAudioProfile.MINIMAL_EDITORIAL,
            NavChrome.BOTTOM_EDITORIAL to UiAudioProfile.MINIMAL_EDITORIAL,
            NavChrome.LEFT_RAIL to UiAudioProfile.MINIMAL_EDITORIAL,
            NavChrome.TOP_PIVOT to UiAudioProfile.MINIMAL_EDITORIAL,
            NavChrome.COMPACT_DOCK to UiAudioProfile.MINIMAL_EDITORIAL,
            NavChrome.BRUTALIST to UiAudioProfile.MINIMAL_EDITORIAL,
        )

        assertEquals(NavChrome.entries.toSet(), expected.keys)
        for ((chrome, profile) in expected) {
            assertEquals("Profile mismatch for $chrome", profile, resolveUiAudioProfile(chrome, packThemeEnabled = true))
            assertEquals(
                "Neutral fallback mismatch for $chrome",
                UiAudioProfile.NEUTRAL,
                resolveUiAudioProfile(chrome, packThemeEnabled = false),
            )
        }
    }

    @Test
    fun cachedSynthesisProducesDistinctNonSilentPcmAcrossProfilesAndReusesBuffers() {
        val settings = MutableStateFlow(AudioSettings())
        val sounds = LocalUiSounds(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            settings = settings,
            clockMs = { 1000L },
            interactionSink = { _, _ -> },
            eventSink = { _, _ -> },
        )

        for (profile in UiAudioProfile.entries) {
            for (cue in UiInteractionSound.entries) {
                val first = sounds.getOrSynthesizeInteractionPcm(cue, profile)
                val second = sounds.getOrSynthesizeInteractionPcm(cue, profile)
                assertSame("PCM cache must return identical buffer for $profile/$cue", first, second)
                assertTrue("PCM buffer must be non-empty for $profile/$cue", first.isNotEmpty())
                val expectedFrames = (LocalUiSounds.SAMPLE_RATE * LocalUiSounds.interactionDurationMsFor(cue) / 1_000L).toInt()
                assertTrue(
                    "PCM buffer must match mono frame count for $profile/$cue (expected ~$expectedFrames, got ${first.size})",
                    abs(first.size - expectedFrames) <= 10,
                )
                val peak = first.maxOf { abs(it.toInt()) }
                assertTrue("PCM buffer must be audible for $profile/$cue", peak > 200)
            }
        }

        // Switching pack theme changes cue timbre between pack-matched profiles and NEUTRAL.
        val retroTap = sounds.getOrSynthesizeInteractionPcm(UiInteractionSound.BUTTON_TAP, UiAudioProfile.RETRO_CONSOLE)
        val scifiTap = sounds.getOrSynthesizeInteractionPcm(UiInteractionSound.BUTTON_TAP, UiAudioProfile.TACTICAL_SCIFI)
        val glassTap = sounds.getOrSynthesizeInteractionPcm(UiInteractionSound.BUTTON_TAP, UiAudioProfile.GLASS_AND_AQUA)
        val minimalTap = sounds.getOrSynthesizeInteractionPcm(UiInteractionSound.BUTTON_TAP, UiAudioProfile.MINIMAL_EDITORIAL)
        val neutralTap = sounds.getOrSynthesizeInteractionPcm(UiInteractionSound.BUTTON_TAP, UiAudioProfile.NEUTRAL)

        assertFalse(retroTap.contentEquals(neutralTap))
        assertFalse(scifiTap.contentEquals(neutralTap))
        assertFalse(glassTap.contentEquals(neutralTap))
        assertFalse(minimalTap.contentEquals(neutralTap))
        assertFalse(retroTap.contentEquals(glassTap))
    }

    @Test
    fun masterMuteAndInteractionToggleGatePlaybackWhilePreservingViewerChimes() {
        val settings = MutableStateFlow(
            AudioSettings(
                masterMuted = false,
                masterVolume = 1.0f,
                uiSoundsOn = true,
                uiSoundsVolume = 0.7f,
                uiInteractionSoundsOn = true,
                uiPackAudioThemeEnabled = true,
            ),
        )
        var now = 1000L
        val playedInteractions = mutableListOf<Pair<ShortArray, Float>>()
        val playedEvents = mutableListOf<Pair<UiSoundEffect, Float>>()
        val sounds = LocalUiSounds(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            settings = settings,
            clockMs = { now },
            interactionSink = { pcm, vol -> playedInteractions += pcm to vol },
            eventSink = { effect, vol -> playedEvents += effect to vol },
        )

        // Enabled: plays Pip-Boy (Retro Console) cue at effective volume 0.7f.
        sounds.playInteraction(UiInteractionSound.BUTTON_TAP, NavChrome.PIP_BOY)
        assertEquals(1, playedInteractions.size)
        assertEquals(0.7f, playedInteractions.last().second, 0.001f)
        val retroPcm = playedInteractions.last().first

        // Disabling pack acoustic themes switches timbre to NEUTRAL.
        now += 100L
        settings.value = settings.value.copy(uiPackAudioThemeEnabled = false)
        sounds.playInteraction(UiInteractionSound.BUTTON_TAP, NavChrome.PIP_BOY)
        assertEquals(2, playedInteractions.size)
        val neutralPcm = playedInteractions.last().first
        assertNotEquals(retroPcm.contentHashCode(), neutralPcm.contentHashCode())

        // Toggling off interaction cues silences interaction sounds while keeping viewer event chimes working.
        now += 100L
        settings.value = settings.value.copy(uiInteractionSoundsOn = false)
        sounds.playInteraction(UiInteractionSound.TAB_SWITCH, NavChrome.LCARS_SPLIT_FRAME)
        assertEquals(2, playedInteractions.size)
        assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED))
        assertEquals(1, playedEvents.size)
        assertEquals(UiSoundEffect.IM_RECEIVED, playedEvents.last().first)

        // Enabling world master mute keeps both interaction cues and viewer event chimes active.
        now += 100L
        settings.value = settings.value.copy(uiInteractionSoundsOn = true, masterMuted = true)
        sounds.playInteraction(UiInteractionSound.DRAWER_OPEN, NavChrome.LIQUID_GLASS)
        assertTrue(sounds.play(UiSoundEffect.TELEPORT))
        assertEquals(3, playedInteractions.size)
        assertEquals(2, playedEvents.size)

        // Disabling UI sounds silences both interaction cues and viewer event chimes immediately.
        now += 100L
        settings.value = settings.value.copy(uiSoundsOn = false)
        sounds.playInteraction(UiInteractionSound.DRAWER_OPEN, NavChrome.LIQUID_GLASS)
        assertFalse(sounds.play(UiSoundEffect.TELEPORT))
        assertEquals(3, playedInteractions.size)
        assertEquals(2, playedEvents.size)
    }

    @Test
    fun rateLimiterThrottlesRapidSliderDetentsWithoutBlockingLayoutSwitch() {
        val limiter = UiInteractionRateLimiter(
            sliderMinIntervalMs = 35L,
            sameCueMinIntervalMs = 18L,
        )

        assertTrue(limiter.shouldEmit(UiInteractionSound.SLIDER_DETENT, nowMs = 100L))
        assertFalse(limiter.shouldEmit(UiInteractionSound.SLIDER_DETENT, nowMs = 110L))
        assertFalse(limiter.shouldEmit(UiInteractionSound.SLIDER_DETENT, nowMs = 134L))
        assertTrue(limiter.shouldEmit(UiInteractionSound.SLIDER_DETENT, nowMs = 135L))

        // Distinct cues are independent, and LAYOUT_SWITCH is never throttled.
        assertTrue(limiter.shouldEmit(UiInteractionSound.BUTTON_TAP, nowMs = 136L))
        assertFalse(limiter.shouldEmit(UiInteractionSound.BUTTON_TAP, nowMs = 145L))
        assertTrue(limiter.shouldEmit(UiInteractionSound.BUTTON_TAP, nowMs = 154L))
        assertTrue(limiter.shouldEmit(UiInteractionSound.LAYOUT_SWITCH, nowMs = 154L))
        assertTrue(limiter.shouldEmit(UiInteractionSound.LAYOUT_SWITCH, nowMs = 155L))
    }

    @Test
    fun performToggleHelperDispatchesOnAndOffSemantics() {
        val captured = mutableListOf<UiInteractionSound>()
        LinkpointUiAudio.performToggle({ captured += it }, checked = true)
        LinkpointUiAudio.performToggle({ captured += it }, checked = false)
        assertEquals(listOf(UiInteractionSound.TOGGLE_ON, UiInteractionSound.TOGGLE_OFF), captured)
    }
}
