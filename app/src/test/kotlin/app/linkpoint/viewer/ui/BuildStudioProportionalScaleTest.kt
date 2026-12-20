package app.linkpoint.viewer.ui

import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pure-Kotlin unit tests for [computeProportionalScale].
 */
class BuildStudioProportionalScaleTest {

    @Test
    fun uniformUpscalingAndDownscalingPreservesProportions() {
        val anchor = Vec3(1f, 1f, 1f)

        val up = computeProportionalScale(
            editedAxis = ScaleAxis.X,
            newValue = 2.5f,
            anchor = anchor,
        )
        assertEquals(2.5f, up.x, 1e-4f)
        assertEquals(2.5f, up.y, 1e-4f)
        assertEquals(2.5f, up.z, 1e-4f)

        val down = computeProportionalScale(
            editedAxis = ScaleAxis.Y,
            newValue = 0.25f,
            anchor = anchor,
        )
        assertEquals(0.25f, down.x, 1e-4f)
        assertEquals(0.25f, down.y, 1e-4f)
        assertEquals(0.25f, down.z, 1e-4f)
    }

    @Test
    fun nonUniformRatiosScaleAcrossAllAxes() {
        val anchor = Vec3(1.5f, 1.0f, 0.75f)

        val fromX = computeProportionalScale(ScaleAxis.X, 3.0f, anchor)
        assertEquals(3.0f, fromX.x, 1e-4f)
        assertEquals(2.0f, fromX.y, 1e-4f)
        assertEquals(1.5f, fromX.z, 1e-4f)

        val fromY = computeProportionalScale(ScaleAxis.Y, 0.5f, anchor)
        assertEquals(0.75f, fromY.x, 1e-4f)
        assertEquals(0.5f, fromY.y, 1e-4f)
        assertEquals(0.375f, fromY.z, 1e-4f)

        val fromZ = computeProportionalScale(ScaleAxis.Z, 1.5f, anchor)
        assertEquals(3.0f, fromZ.x, 1e-4f)
        assertEquals(2.0f, fromZ.y, 1e-4f)
        assertEquals(1.5f, fromZ.z, 1e-4f)
    }

    @Test
    fun lowerBoundClampStopsUniformlyWhenShortestAxisHitsMinimum() {
        val anchor = Vec3(1.5f, 1.0f, 0.75f)

        // Setting X to 0.01 would push Z below 0.01 (to 0.005); uniform factor stops when Z == 0.01
        val clamped = computeProportionalScale(ScaleAxis.X, 0.01f, anchor)
        assertEquals(0.02f, clamped.x, 1e-4f)
        assertEquals(0.013333f, clamped.y, 1e-4f)
        assertEquals(0.01f, clamped.z, 1e-4f)
        // Exact 2:1 ratio between X and Z is preserved
        assertEquals(2.0f, clamped.x / clamped.z, 1e-3f)
    }

    @Test
    fun upperBoundClampStopsUniformlyWhenLongestAxisHitsMaximum() {
        val anchor = Vec3(1.5f, 1.0f, 0.75f)

        // Setting Z to 50 would push X above 64 (to 100); uniform factor stops when X == 64
        val clamped = computeProportionalScale(ScaleAxis.Z, 50f, anchor)
        assertEquals(64f, clamped.x, 1e-4f)
        assertEquals(42.666668f, clamped.y, 1e-4f)
        assertEquals(32f, clamped.z, 1e-4f)
        // Exact 2:1 ratio between X and Z is preserved
        assertEquals(2.0f, clamped.x / clamped.z, 1e-3f)
    }

    @Test
    fun nonPositiveOrNonFiniteNewValueReturnsClampedAnchor() {
        val anchor = Vec3(2.0f, 1.0f, 0.5f)

        val zero = computeProportionalScale(ScaleAxis.X, 0f, anchor)
        assertEquals(anchor, zero)

        val negative = computeProportionalScale(ScaleAxis.Y, -3f, anchor)
        assertEquals(anchor, negative)

        val nan = computeProportionalScale(ScaleAxis.Z, Float.NaN, anchor)
        assertEquals(anchor, nan)
    }
}
