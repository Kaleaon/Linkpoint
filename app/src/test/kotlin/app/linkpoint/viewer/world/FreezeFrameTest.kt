package app.linkpoint.viewer.world

import app.linkpoint.viewer.ui.TopCenterBannerKind
import app.linkpoint.viewer.ui.WorldHudBannerQueue
import app.linkpoint.viewer.world.shared.FreezeFrameClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behavioral unit tests for the shared Freeze Frame contract ([WorldRenderEngine],
 * [FakeWorldRenderEngine]), simulation clock gating ([FreezeFrameClock] shared by
 * [WorldRenderer] and `GlesWorldRenderer`), automatic unfreeze triggers, and the
 * top-center [TopCenterBannerKind.WORLD_FROZEN] banner priority.
 */
class FreezeFrameTest {

    @Test
    fun fakeWorldRenderEngineDefaultsToUnfrozenAndToggles() {
        val filamentFake = FakeWorldRenderEngine(RenderEngineBackend.FILAMENT)
        val glesFake = FakeWorldRenderEngine(RenderEngineBackend.OPENGL_ES)

        assertFalse(filamentFake.freezeFrameEnabled)
        assertFalse(glesFake.freezeFrameEnabled)

        filamentFake.freezeFrameEnabled = true
        glesFake.freezeFrameEnabled = true
        assertTrue(filamentFake.freezeFrameEnabled)
        assertTrue(glesFake.freezeFrameEnabled)

        filamentFake.freezeFrameEnabled = false
        glesFake.freezeFrameEnabled = false
        assertFalse(filamentFake.freezeFrameEnabled)
        assertFalse(glesFake.freezeFrameEnabled)
    }

    @Test
    fun freezeFrameClockHoldsElapsedAndEnvTimeConstantWhileFrozen() {
        val clock = FreezeFrameClock()

        // Normal playback advances both simulation clocks.
        val dt1 = clock.advance(0.016f, frozen = false)
        assertEquals(0.016f, dt1, 1e-6f)
        assertEquals(0.016f, clock.elapsedSeconds, 1e-6f)
        assertEquals(0.016f, clock.envTimeSeconds, 1e-6f)
        assertFalse(clock.consumeResumeEdge(frozen = false))

        // While frozen, both clocks hold constant and effective simulation dt is 0.
        repeat(60) {
            assertFalse(clock.consumeResumeEdge(frozen = true))
            val frozenDt = clock.advance(0.016f, frozen = true)
            assertEquals(0f, frozenDt, 1e-6f)
            assertEquals(0.016f, clock.elapsedSeconds, 1e-6f)
            assertEquals(0.016f, clock.envTimeSeconds, 1e-6f)
        }

        // Resuming fires consumeResumeEdge exactly once and continues smoothly without jumping.
        assertTrue(clock.consumeResumeEdge(frozen = false))
        assertFalse(clock.consumeResumeEdge(frozen = false))

        val dtAfterResume = clock.advance(0.020f, frozen = false)
        assertEquals(0.020f, dtAfterResume, 1e-6f)
        assertEquals(0.036f, clock.elapsedSeconds, 1e-6f)
        assertEquals(0.036f, clock.envTimeSeconds, 1e-6f)
    }

    @Test
    fun freezeFrameClockIgnoresNonFiniteAndNegativeDeltas() {
        val clock = FreezeFrameClock()
        assertEquals(0f, clock.advance(-0.5f, frozen = false), 1e-6f)
        assertEquals(0f, clock.advance(Float.NaN, frozen = false), 1e-6f)
        assertEquals(0f, clock.advance(Float.POSITIVE_INFINITY, frozen = false), 1e-6f)
        assertEquals(0f, clock.elapsedSeconds, 1e-6f)
        assertEquals(0f, clock.envTimeSeconds, 1e-6f)
    }

    @Test
    fun autoUnfreezePolicyTriggersOnVideoStartRegionChangeTeleportAndDisconnect() {
        assertFalse(FreezeFrameClock.shouldAutoUnfreeze())
        assertTrue(FreezeFrameClock.shouldAutoUnfreeze(videoRecordingStarting = true))
        assertTrue(FreezeFrameClock.shouldAutoUnfreeze(regionChanged = true))
        assertTrue(FreezeFrameClock.shouldAutoUnfreeze(teleportActive = true))
        assertTrue(FreezeFrameClock.shouldAutoUnfreeze(sessionDisconnected = true))
    }

    @Test
    fun worldFrozenBannerPrioritizesAboveCameraResetAndYieldsToCaptureStatus() {
        // Active Freeze Frame shows WORLD_FROZEN even when orbiting (cameraDecoupled = true).
        assertEquals(
            TopCenterBannerKind.WORLD_FROZEN,
            WorldHudBannerQueue.selectHighestPriority(
                worldFrozen = true,
                cameraDecoupled = true,
            ),
        )

        // Active capture status takes priority over WORLD_FROZEN.
        assertEquals(
            TopCenterBannerKind.CAPTURE_STATUS,
            WorldHudBannerQueue.selectHighestPriority(
                captureStatusVisible = true,
                worldFrozen = true,
                cameraDecoupled = true,
            ),
        )

        // When worldFrozen is suppressed during capture, no WORLD_FROZEN banner is selected.
        assertNull(
            WorldHudBannerQueue.selectHighestPriority(
                worldFrozen = false,
            ),
        )
    }
}
