package app.linkpoint.viewer.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FilamentBeginFrameBackoffTest {
    @Test
    fun `healthy frames never defer beginFrame or optional offscreen work`() {
        val backoff = FilamentBeginFrameBackoff()
        repeat(10) {
            assertTrue(backoff.shouldAttemptBeginFrame())
            assertFalse(backoff.shouldDeferOptionalWork(gpuFallenBehind = false))
            backoff.onBeginFrameAccepted()
        }
        assertEquals(0L, backoff.consecutiveSkippedFrames)
        assertEquals(0, backoff.remainingCooldownTicks)
        assertEquals(0L, backoff.deferredTickCount)
    }

    @Test
    fun `consecutive skipped frames ramp bounded cooldown and reset immediately on accept`() {
        val backoff = FilamentBeginFrameBackoff()

        // 1st skip: no cooldown yet so transient single-frame misses recover immediately.
        assertTrue(backoff.shouldAttemptBeginFrame())
        backoff.onBeginFrameSkipped()
        assertEquals(1L, backoff.consecutiveSkippedFrames)
        assertEquals(0, backoff.remainingCooldownTicks)
        assertTrue(backoff.shouldDeferOptionalWork(gpuFallenBehind = false))

        // 2nd skip: 1 cooldown tick before next beginFrame attempt.
        assertTrue(backoff.shouldAttemptBeginFrame())
        backoff.onBeginFrameSkipped()
        assertEquals(2L, backoff.consecutiveSkippedFrames)
        assertEquals(1, backoff.remainingCooldownTicks)
        assertFalse(backoff.shouldAttemptBeginFrame())
        assertEquals(1L, backoff.deferredTickCount)
        assertTrue(backoff.shouldAttemptBeginFrame())

        // 3rd skip: still 1 cooldown tick.
        backoff.onBeginFrameSkipped()
        assertEquals(1, backoff.remainingCooldownTicks)
        assertFalse(backoff.shouldAttemptBeginFrame())
        assertTrue(backoff.shouldAttemptBeginFrame())

        // 4th skip: 2 cooldown ticks.
        backoff.onBeginFrameSkipped()
        assertEquals(2, backoff.remainingCooldownTicks)
        assertFalse(backoff.shouldAttemptBeginFrame())
        assertFalse(backoff.shouldAttemptBeginFrame())
        assertTrue(backoff.shouldAttemptBeginFrame())

        // 5th skip: 2 cooldown ticks.
        backoff.onBeginFrameSkipped()
        assertEquals(2, backoff.remainingCooldownTicks)
        assertFalse(backoff.shouldAttemptBeginFrame())
        assertFalse(backoff.shouldAttemptBeginFrame())
        assertTrue(backoff.shouldAttemptBeginFrame())

        // 6th and 7th skips: capped at MAX_COOLDOWN_TICKS (3).
        backoff.onBeginFrameSkipped()
        assertEquals(FilamentBeginFrameBackoff.MAX_COOLDOWN_TICKS, backoff.remainingCooldownTicks)
        repeat(FilamentBeginFrameBackoff.MAX_COOLDOWN_TICKS) {
            assertFalse(backoff.shouldAttemptBeginFrame())
        }
        assertTrue(backoff.shouldAttemptBeginFrame())

        backoff.onBeginFrameSkipped()
        assertEquals(FilamentBeginFrameBackoff.MAX_COOLDOWN_TICKS, backoff.remainingCooldownTicks)

        // First accepted frame immediately clears consecutive skips and cooldown.
        backoff.onBeginFrameAccepted()
        assertEquals(0L, backoff.consecutiveSkippedFrames)
        assertEquals(0, backoff.remainingCooldownTicks)
        assertTrue(backoff.shouldAttemptBeginFrame())
        assertFalse(backoff.shouldDeferOptionalWork(gpuFallenBehind = false))
    }

    @Test
    fun `capture bypasses cooldown and lifecycle reset clears active backoff`() {
        val backoff = FilamentBeginFrameBackoff()
        repeat(4) { backoff.onBeginFrameSkipped() }
        assertEquals(2, backoff.remainingCooldownTicks)

        // Panorama capture bypasses cooldown without mutating remainingCooldownTicks.
        assertTrue(backoff.shouldAttemptBeginFrame(bypassForCapture = true))
        assertEquals(2, backoff.remainingCooldownTicks)

        // Explicit gpuFallenBehind defers optional work even when consecutive skips are 0.
        backoff.reset()
        assertEquals(0L, backoff.consecutiveSkippedFrames)
        assertEquals(0, backoff.remainingCooldownTicks)
        assertTrue(backoff.shouldAttemptBeginFrame())
        assertTrue(backoff.shouldDeferOptionalWork(gpuFallenBehind = true))
        assertFalse(backoff.shouldDeferOptionalWork(gpuFallenBehind = false))
    }
}
