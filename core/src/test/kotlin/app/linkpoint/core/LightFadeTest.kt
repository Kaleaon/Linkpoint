package app.linkpoint.core

import app.linkpoint.core.scene.LightCandidate
import app.linkpoint.core.scene.LightParams
import app.linkpoint.core.scene.NearbyLightFader
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.*
import org.junit.Test

/**
 * Punctual-light fade hysteresis (design §6, E-3): the viewer's
 * `calcNearbyLights` UPDATE/FIND/INSERT + `setupHWLights` fade tick
 * (`LIGHT_FADE_TIME` = 0.2 s), ported from iOS `NearbyLightFader`
 * (mirror cycle 6, verified by transliteration). Vectors V1–V6 are
 * the iOS doc's numbers: camera at origin, farClip 512 (deferred)
 * unless noted, light radius 10 / intensity 1, dt = 1/60.
 */
class LightFadeTest {
    private val cam = Vec3.ZERO
    private val dt = 1f / 60f

    private fun light(
        localId: Long,
        x: Float,
        radius: Float = 10f,
        intensity: Float = 1f,
        isMoving: Boolean = false,
        isSelected: Boolean = false,
    ) = LightCandidate(
        localId,
        Vec3(x, 0f, 0f),
        LightParams(1f, 1f, 1f, intensity, radius, 0.75f, 0f),
        isMoving,
        isSelected,
    )

    /** Run [frames] updates with the same candidates; return the last shown list. */
    private fun settle(fader: NearbyLightFader, candidates: List<LightCandidate>, frames: Int, deferred: Boolean = true) = (1..frames).fold(emptyList<app.linkpoint.core.scene.FadedNearbyLight>()) { _, _ ->
        fader.update(candidates, cam, farClip = 512f, deferred = deferred, frameIntervalSeconds = dt)
    }

    @Test fun v1FadeIn() {
        // One light at x=15 (distance 5). Frame 1: not shown (visibility 0).
        // Frame 2: 0.0833. Frame 12: 0.9167. Frame 13: 1.0.
        val fader = NearbyLightFader()
        val candidates = listOf(light(1, 15f))
        assertTrue(fader.update(candidates, cam, 512f, true, dt).isEmpty())
        val frame2 = fader.update(candidates, cam, 512f, true, dt)
        assertEquals(0.0833f, frame2.single().visibility, 0.001f)
        var shown = frame2
        for (i in 3..12) shown = fader.update(candidates, cam, 512f, true, dt)
        assertEquals(0.9167f, shown.single().visibility, 0.001f)
        shown = fader.update(candidates, cam, 512f, true, dt)
        assertEquals(1.0f, shown.single().visibility, 0.001f)
    }

    @Test fun v2FadeOut() {
        // Light fully visible, then moves to x=600. Frame 1 out of range:
        // visibility 0.9995 (fade -0.0001). Frame 12: 0.0828. Frame 13: dropped.
        val fader = NearbyLightFader()
        val inRange = listOf(light(1, 15f))
        settle(fader, inRange, 14)
        val outOfRange = listOf(light(1, 600f))
        val frame1 = fader.update(outOfRange, cam, 512f, true, dt)
        assertEquals(0.9995f, frame1.single().visibility, 0.001f)
        var shown = frame1
        for (i in 2..12) shown = fader.update(outOfRange, cam, 512f, true, dt)
        assertEquals(0.0828f, shown.single().visibility, 0.001f)
        shown = fader.update(outOfRange, cam, 512f, true, dt)
        assertTrue(shown.isEmpty())
        assertNull(fader.fade(1))
    }

    @Test fun v3ReversalPreservesVisibility() {
        // A light at fade 0.15 (visibility 0.75) leaving range flips to
        // fade -0.05 — visibility 1 + (-0.05/0.2) = 0.75, unchanged, now
        // falling. (The check run confirms the mechanism at fade 0.1667
        // -> visibility 0.8333 preserved.)
        val fader = NearbyLightFader()
        val candidates = listOf(light(1, 15f))
        settle(fader, candidates, 9)
        assertEquals(0.15f, fader.fade(1)!!, 0.001f)
        val outOfRange = listOf(light(1, 600f))
        val frameOut = fader.update(outOfRange, cam, 512f, true, dt)
        assertEquals(0.75f, frameOut.single().visibility, 0.001f)
        assertTrue(fader.fade(1)!! < 0f)

        val fader2 = NearbyLightFader()
        settle(fader2, candidates, 10)
        assertEquals(0.1667f, fader2.fade(1)!!, 0.001f)
        val frameOut2 = fader2.update(outOfRange, cam, 512f, true, dt)
        assertEquals(0.8333f, frameOut2.single().visibility, 0.001f)
    }

    @Test fun v3ReversalFadesBackIn() {
        // A light fading out that comes back in range reverses direction
        // keeping its visibility, then fades back to full.
        val fader = NearbyLightFader()
        val candidates = listOf(light(1, 15f))
        settle(fader, candidates, 14)
        val outOfRange = listOf(light(1, 600f))
        fader.update(outOfRange, cam, 512f, true, dt) // fade -0.0001 -> ticking out
        val backIn = fader.update(candidates, cam, 512f, true, dt)
        assertTrue(backIn.single().visibility > 0.9f)
        assertTrue(fader.fade(1)!! > 0f)
        val settled = settle(fader, candidates, 14)
        assertEquals(1.0f, settled.single().visibility, 0.001f)
    }

    @Test fun v4NonDeferredReplacement() {
        // 6 settled lights (distances 10..60), a 7th arrives at distance 15.
        // Frame 1: the 7th is NOT inserted; the farthest (distance 60) is
        // marked to fade out. Frames 2-12: the old 6 still shown, the 7th
        // waiting. Frame 13: the farthest drops, the 7th joins at fade 0
        // (not shown). Frame 14: the 7th shown, closest first (0.0833).
        val fader = NearbyLightFader()
        val six = (1..6).map { i -> light(i.toLong(), (10 + i * 10).toFloat()) }
        settle(fader, six, 14, deferred = false)
        val seven = six + light(7, 25f)
        val frame1 = fader.update(seven, cam, 512f, false, dt)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), frame1.map { it.localId })
        assertEquals(0.9995f, frame1.single { it.localId == 6L }.visibility, 0.001f)
        var shown = frame1
        for (i in 2..12) {
            shown = fader.update(seven, cam, 512f, false, dt)
            assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), shown.map { it.localId })
        }
        shown = fader.update(seven, cam, 512f, false, dt) // frame 13
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), shown.map { it.localId })
        assertNull(fader.fade(6))
        shown = fader.update(seven, cam, 512f, false, dt) // frame 14
        assertEquals(listOf(1L, 7L, 2L, 3L, 4L, 5L), shown.map { it.localId })
        assertEquals(0.0833f, shown.single { it.localId == 7L }.visibility, 0.001f)
    }

    @Test fun v5SelectedLightStays() {
        // Selected light at x=600 stays: distance 0, fades in and never fades out.
        val fader = NearbyLightFader()
        val candidates = listOf(light(1, 600f, isSelected = true))
        val shown = settle(fader, candidates, 14)
        assertEquals(1.0f, shown.single().visibility, 0.001f)
        assertEquals(0f, shown.single().distance, 0.001f)
    }

    @Test fun v6IntensityGateFadesOut() {
        // A settled light dimmed to intensity 0.0005 fades out exactly like
        // an out-of-range light (first dim frame visibility 0.9995).
        val fader = NearbyLightFader()
        val candidates = listOf(light(1, 15f))
        settle(fader, candidates, 14)
        val dimmed = listOf(light(1, 15f, intensity = 0.0005f))
        val frame1 = fader.update(dimmed, cam, 512f, true, dt)
        assertEquals(0.9995f, frame1.single().visibility, 0.001f)
        var shown = frame1
        for (i in 2..13) shown = fader.update(dimmed, cam, 512f, true, dt)
        assertTrue(shown.isEmpty())
        assertNull(fader.fade(1))
    }

    @Test fun localLightCountBelowOneClears() {
        // The viewer leaves a STALE set; the shell clears instead — turning
        // lights off must turn them off. A light re-enters at fade 0 after.
        val fader = NearbyLightFader()
        val candidates = listOf(light(1, 15f))
        settle(fader, candidates, 14)
        assertTrue(fader.update(candidates, cam, 512f, true, dt, localLightCount = 0).isEmpty())
        assertNull(fader.fade(1))
        assertTrue(fader.update(candidates, cam, 512f, true, dt).isEmpty()) // re-enters at fade 0
        val shown = fader.update(candidates, cam, 512f, true, dt)
        assertEquals(0.0833f, shown.single().visibility, 0.001f)
    }

    @Test fun forgetDropsEntry() {
        val fader = NearbyLightFader()
        val candidates = listOf(light(1, 15f))
        settle(fader, candidates, 14)
        fader.forget(1)
        assertNull(fader.fade(1))
        assertTrue(fader.update(candidates, cam, 512f, true, dt).isEmpty()) // re-enters at fade 0
    }

    @Test fun resetClearsAll() {
        val fader = NearbyLightFader()
        val candidates = listOf(light(1, 15f), light(2, 25f))
        settle(fader, candidates, 14)
        fader.reset()
        assertNull(fader.fade(1))
        assertNull(fader.fade(2))
        assertTrue(fader.update(candidates, cam, 512f, true, dt).isEmpty())
    }

    @Test fun fadeInspectionAndFadedValues() {
        // New light: stored fade advances by the frame interval each tick;
        // faded colour/intensity are the params times visibility.
        val fader = NearbyLightFader()
        val candidates = listOf(light(1, 15f))
        fader.update(candidates, cam, 512f, true, dt)
        assertEquals(dt, fader.fade(1)!!, 0.001f)
        val shown = fader.update(candidates, cam, 512f, true, dt)
        val faded = shown.single()
        assertEquals(0.0833f, faded.visibility, 0.001f)
        assertEquals(faded.params.intensity * faded.visibility, faded.fadedIntensity, 0.001f)
        assertEquals(faded.params.colorR * faded.visibility, faded.fadedColorR, 0.001f)
        assertFalse(faded.isSpotlight)
    }

    @Test fun objectGoneDropsEntryOutright() {
        // The shell analogue of the viewer's LIGHT-state drop: an object
        // that vanishes from the candidate list forgets its fade state
        // (no fade-out — it is gone, not out of range).
        val fader = NearbyLightFader()
        val candidates = listOf(light(1, 15f), light(2, 25f))
        settle(fader, candidates, 14)
        val shown = fader.update(listOf(light(2, 25f)), cam, 512f, true, dt)
        assertEquals(listOf(2L), shown.map { it.localId })
        assertNull(fader.fade(1))
    }

    @Test fun hasActiveFadesTracksFadeInSettledFadeOutAndReversal() {
        val fader = NearbyLightFader()
        assertFalse("empty fader must have no active fades", fader.hasActiveFades)

        val inRange = listOf(light(1, 15f))
        val outOfRange = listOf(light(1, 600f))

        // Frame 1: new light enters at fade 0 -> ticks to dt (< LIGHT_FADE_TIME).
        fader.update(inRange, cam, 512f, true, dt)
        assertTrue("fade-in frame 1 must report active fades", fader.hasActiveFades)

        // Still fading in at frame 9 (fade ≈ 0.15 < 0.2).
        settle(fader, inRange, 8)
        assertTrue("mid fade-in must report active fades", fader.hasActiveFades)

        // Reverse to fade-out mid-fade: still active.
        fader.update(outOfRange, cam, 512f, true, dt)
        assertTrue("reversal to fade-out must report active fades", fader.hasActiveFades)

        // Reverse back in and settle completely.
        settle(fader, inRange, 14)
        assertFalse("fully settled lights must not report active fades", fader.hasActiveFades)

        // Leave range: enters fade-out (< 0 < LIGHT_FADE_TIME).
        fader.update(outOfRange, cam, 512f, true, dt)
        assertTrue("fade-out must report active fades", fader.hasActiveFades)

        // Settle fade-out until dropped.
        settle(fader, outOfRange, 14)
        assertFalse("empty set after fade-out must not report active fades", fader.hasActiveFades)
    }

    @Test fun updateIntoMatchesUpdateAcrossMultiFrameReuse() {
        val direct = NearbyLightFader()
        val buffered = NearbyLightFader()
        val scratchOut = ArrayList<app.linkpoint.core.scene.FadedNearbyLight>()
        val candidatesA = (1..8).map { i -> light(i.toLong(), (8 + i * 5).toFloat()) }
        val candidatesB = candidatesA.drop(2) + light(9, 12f)

        repeat(20) { frame ->
            val current = if (frame < 10) candidatesA else candidatesB
            val expected = direct.update(current, cam, 512f, deferred = false, frameIntervalSeconds = dt)
            buffered.updateInto(scratchOut, current, cam, 512f, deferred = false, frameIntervalSeconds = dt)
            assertEquals("frame $frame output must match", expected, scratchOut)
            assertEquals("frame $frame hasActiveFades must match", direct.hasActiveFades, buffered.hasActiveFades)
        }
    }
}
