package app.linkpoint.viewer.ui.components

import android.os.Build
import android.view.HapticFeedbackConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkpointHapticsTest {

    @Test
    fun api34ConstantsMatchAndroidSdkAbi() {
        assertEquals(HapticFeedbackConstants.GESTURE_START, LinkpointHaptics.API30_GESTURE_START)
        assertEquals(HapticFeedbackConstants.CONFIRM, LinkpointHaptics.API30_CONFIRM)
        assertEquals(HapticFeedbackConstants.REJECT, LinkpointHaptics.API30_REJECT)
        assertEquals(HapticFeedbackConstants.TOGGLE_ON, LinkpointHaptics.API34_TOGGLE_ON)
        assertEquals(HapticFeedbackConstants.TOGGLE_OFF, LinkpointHaptics.API34_TOGGLE_OFF)
        assertEquals(HapticFeedbackConstants.SEGMENT_TICK, LinkpointHaptics.API34_SEGMENT_TICK)
        assertEquals(HapticFeedbackConstants.SEGMENT_FREQUENT_TICK, LinkpointHaptics.API34_SEGMENT_FREQUENT_TICK)
    }

    @Test
    fun resolveConstantUsesRichestConstantsOnApi34Plus() {
        val sdk = Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        assertEquals(HapticFeedbackConstants.TOGGLE_ON, LinkpointHaptics.resolveConstant(HapticEffect.TOGGLE_ON, sdk))
        assertEquals(HapticFeedbackConstants.TOGGLE_OFF, LinkpointHaptics.resolveConstant(HapticEffect.TOGGLE_OFF, sdk))
        assertEquals(HapticFeedbackConstants.SEGMENT_TICK, LinkpointHaptics.resolveConstant(HapticEffect.SELECTION_TICK, sdk))
        assertEquals(HapticFeedbackConstants.SEGMENT_FREQUENT_TICK, LinkpointHaptics.resolveConstant(HapticEffect.SLIDER_STEP, sdk))
        assertEquals(HapticFeedbackConstants.CONTEXT_CLICK, LinkpointHaptics.resolveConstant(HapticEffect.CHIP_TAP, sdk))
        assertEquals(HapticFeedbackConstants.CONFIRM, LinkpointHaptics.resolveConstant(HapticEffect.VIEWPORT_PICK, sdk))
        assertEquals(HapticFeedbackConstants.CONTEXT_CLICK, LinkpointHaptics.resolveConstant(HapticEffect.VIEWPORT_QUICK_TOUCH, sdk))
        assertEquals(HapticFeedbackConstants.VIRTUAL_KEY, LinkpointHaptics.resolveConstant(HapticEffect.HUD_TAP, sdk))
        assertEquals(HapticFeedbackConstants.KEYBOARD_TAP, LinkpointHaptics.resolveConstant(HapticEffect.MOVEMENT_PRESS, sdk))
        assertEquals(HapticFeedbackConstants.GESTURE_START, LinkpointHaptics.resolveConstant(HapticEffect.GESTURE_START, sdk))
        assertEquals(HapticFeedbackConstants.CONFIRM, LinkpointHaptics.resolveConstant(HapticEffect.CONFIRM, sdk))
        assertEquals(HapticFeedbackConstants.REJECT, LinkpointHaptics.resolveConstant(HapticEffect.REJECT, sdk))
    }

    @Test
    fun resolveConstantUsesApi30AndFallsBackForApi34CuesOnApi30To33() {
        val sdk = Build.VERSION_CODES.R
        assertEquals(HapticFeedbackConstants.CONTEXT_CLICK, LinkpointHaptics.resolveConstant(HapticEffect.TOGGLE_ON, sdk))
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, LinkpointHaptics.resolveConstant(HapticEffect.TOGGLE_OFF, sdk))
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, LinkpointHaptics.resolveConstant(HapticEffect.SELECTION_TICK, sdk))
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, LinkpointHaptics.resolveConstant(HapticEffect.SLIDER_STEP, sdk))
        assertEquals(HapticFeedbackConstants.CONFIRM, LinkpointHaptics.resolveConstant(HapticEffect.VIEWPORT_PICK, sdk))
        assertEquals(HapticFeedbackConstants.GESTURE_START, LinkpointHaptics.resolveConstant(HapticEffect.GESTURE_START, sdk))
        assertEquals(HapticFeedbackConstants.CONFIRM, LinkpointHaptics.resolveConstant(HapticEffect.CONFIRM, sdk))
        assertEquals(HapticFeedbackConstants.REJECT, LinkpointHaptics.resolveConstant(HapticEffect.REJECT, sdk))
    }

    @Test
    fun resolveConstantFallsBackSafelyOnApi26To29() {
        val sdk = Build.VERSION_CODES.O
        assertEquals(HapticFeedbackConstants.CONTEXT_CLICK, LinkpointHaptics.resolveConstant(HapticEffect.TOGGLE_ON, sdk))
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, LinkpointHaptics.resolveConstant(HapticEffect.TOGGLE_OFF, sdk))
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, LinkpointHaptics.resolveConstant(HapticEffect.SELECTION_TICK, sdk))
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, LinkpointHaptics.resolveConstant(HapticEffect.SLIDER_STEP, sdk))
        assertEquals(HapticFeedbackConstants.CONTEXT_CLICK, LinkpointHaptics.resolveConstant(HapticEffect.VIEWPORT_PICK, sdk))
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, LinkpointHaptics.resolveConstant(HapticEffect.GESTURE_START, sdk))
        assertEquals(HapticFeedbackConstants.CONTEXT_CLICK, LinkpointHaptics.resolveConstant(HapticEffect.CONFIRM, sdk))
        assertEquals(HapticFeedbackConstants.LONG_PRESS, LinkpointHaptics.resolveConstant(HapticEffect.REJECT, sdk))
    }

    @Test
    fun performReturnsFalseWhenDisabledOrNullView() {
        assertFalse(LinkpointHaptics.perform(view = null, effect = HapticEffect.VIEWPORT_PICK, enabled = true))
        assertFalse(LinkpointHaptics.perform(view = null, effect = HapticEffect.TOGGLE_ON, enabled = false))
        assertFalse(LinkpointHaptics.performToggle(view = null, checked = true, enabled = true))
        assertFalse(LinkpointHaptics.performToggle(view = null, checked = false, enabled = false))
    }

    @Test
    fun steppedSliderTrackerFiresOncePerQualityTierAndHonorsSync() {
        val range = 0f..6f
        val steps = 5 // 7 discrete SL graphics tiers: 0, 1, 2, 3, 4, 5, 6
        val tracker = SliderHapticTracker(initialValue = 2f, valueRange = range, steps = steps)

        // Staying on the same step never fires.
        assertFalse(tracker.onUserValueChange(2.0f, range, steps, nowMs = 100L))
        assertFalse(tracker.onUserValueChange(2.1f, range, steps, nowMs = 150L))

        // Crossing to tier 3 fires once.
        assertTrue(tracker.onUserValueChange(3.0f, range, steps, nowMs = 200L))
        assertFalse(tracker.onUserValueChange(3.0f, range, steps, nowMs = 250L))

        // Rapid scrub within 20ms is throttled; subsequent step after interval fires.
        assertFalse(tracker.onUserValueChange(4.0f, range, steps, nowMs = 210L))
        assertTrue(tracker.onUserValueChange(5.0f, range, steps, nowMs = 250L))

        // Programmatic sync resets baseline without triggering on same value.
        tracker.sync(value = 0f, valueRange = range, steps = steps)
        assertFalse(tracker.onUserValueChange(0f, range, steps, nowMs = 300L))
        assertTrue(tracker.onUserValueChange(1f, range, steps, nowMs = 350L))
    }

    @Test
    fun continuousSliderTrackerQuantizesIntoDetentsAndRateLimits() {
        val range = 0f..100f
        val tracker = SliderHapticTracker(initialValue = 0f, valueRange = range, steps = 0)

        // Small jitter within first 5% bucket does not fire.
        assertFalse(tracker.onUserValueChange(2.0f, range, steps = 0, nowMs = 100L))

        // Crossing 5% detent fires.
        assertTrue(tracker.onUserValueChange(6.0f, range, steps = 0, nowMs = 200L))

        // Next detent within 40ms is throttled.
        assertFalse(tracker.onUserValueChange(12.0f, range, steps = 0, nowMs = 220L))

        // Next detent after >= 40ms fires.
        assertTrue(tracker.onUserValueChange(18.0f, range, steps = 0, nowMs = 260L))
    }

    @Test
    fun zeroSpanSliderRangeNeverThrows() {
        val degenerate = 1f..1f
        assertEquals(0, SliderHapticTracker.computeBucket(1f, degenerate, steps = 0))
        val tracker = SliderHapticTracker(initialValue = 1f, valueRange = degenerate, steps = 0)
        assertFalse(tracker.onUserValueChange(1f, degenerate, steps = 0, nowMs = 100L))
    }
}
