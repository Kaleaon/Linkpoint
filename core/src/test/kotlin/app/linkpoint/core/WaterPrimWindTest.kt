package app.linkpoint.core

import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.WaterPrimWind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI

/**
 * Killer Frost water prims, renderer-specific keys S/W/O (spec §3; Phase 5
 * track, step (c)+(d)): the :core wind/time resolution — time scale scales
 * the elapsed time, wind rotation turns the wave directions in world frame
 * after the prim yaw, wind speed scales their scroll rate. Missing keys
 * reproduce today's values exactly.
 */
class WaterPrimWindTest {

    private val identity = Quat.IDENTITY
    private val yaw90 = Quat.aroundZ((PI / 2).toFloat())

    // Defaults: no keys, no change.

    @Test fun defaultsPassThrough() {
        val r = WaterPrimWind.resolve(floatArrayOf(1f, 0.3f), floatArrayOf(0.4f, 0.75f), identity, null, null, null)
        assertArrayEquals(floatArrayOf(1f, 0.3f), r.largeDirection, 1e-6f)
        assertArrayEquals(floatArrayOf(0.4f, 0.75f), r.smallDirection, 1e-6f)
        assertEquals(1f, r.timeScale, 1e-6f)
        assertEquals(10f, WaterPrimWind.scaledTime(10f, null), 1e-6f)
    }

    // S: time scale.

    @Test fun timeScaleScalesTime() {
        assertEquals(20f, WaterPrimWind.scaledTime(10f, 2f), 1e-6f)
        assertEquals(0f, WaterPrimWind.scaledTime(10f, 0f), 1e-6f)
        assertEquals(40f, WaterPrimWind.scaledTime(10f, 4f), 1e-6f)
        assertEquals(5f, WaterPrimWind.scaledTime(10f, 0.5f), 1e-6f)
    }

    @Test fun timeScaleClampedToSpecRange() {
        assertEquals(40f, WaterPrimWind.scaledTime(10f, 9f), 1e-6f)
        assertEquals(0f, WaterPrimWind.scaledTime(10f, -1f), 1e-6f)
        val r = WaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), identity, null, null, 9f)
        assertEquals(4f, r.timeScale, 1e-6f)
    }

    // O: wind rotation, counterclockwise in XY viewed from +Z.

    @Test fun windRotationTurnsDirections() {
        val r = WaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), identity, null, 90f, null)
        assertArrayEquals(floatArrayOf(0f, 1f), r.largeDirection, 1e-6f)
        assertArrayEquals(floatArrayOf(-1f, 0f), r.smallDirection, 1e-6f)
    }

    @Test fun windRotationFullTurnIsIdentity() {
        val r = WaterPrimWind.resolve(floatArrayOf(1f, 0.3f), floatArrayOf(0.4f, 0.75f), identity, null, 360f, null)
        assertArrayEquals(floatArrayOf(1f, 0.3f), r.largeDirection, 1e-6f)
        assertArrayEquals(floatArrayOf(0.4f, 0.75f), r.smallDirection, 1e-6f)
    }

    @Test fun windRotationHalfTurnFlips() {
        val r = WaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), identity, null, 180f, null)
        assertArrayEquals(floatArrayOf(-1f, 0f), r.largeDirection, 1e-6f)
        assertArrayEquals(floatArrayOf(0f, -1f), r.smallDirection, 1e-6f)
    }

    // W: wind speed scales the scroll rate (direction magnitude).

    @Test fun windSpeedScalesMagnitude() {
        val r = WaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), identity, 2f, null, null)
        assertArrayEquals(floatArrayOf(2f, 0f), r.largeDirection, 1e-6f)
        assertArrayEquals(floatArrayOf(0f, 2f), r.smallDirection, 1e-6f)
        val half = WaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), identity, 0.5f, null, null)
        assertArrayEquals(floatArrayOf(0.5f, 0f), half.largeDirection, 1e-6f)
    }

    @Test fun windSpeedClampedToSpecRange() {
        val fast = WaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), identity, 100f, null, null)
        assertArrayEquals(floatArrayOf(50f, 0f), fast.largeDirection, 1e-6f)
        val slow = WaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), identity, 0f, null, null)
        assertArrayEquals(floatArrayOf(0.1f, 0f), slow.largeDirection, 1e-6f)
    }

    // Composition: yaw first, then wind rotation, then wind speed.

    @Test fun yawThenWindComposes() {
        // Local (1, 0), yaw 90 -> world (0, 1); wind 90 -> (-1, 0); W 2 -> (-2, 0).
        val r = WaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(1f, 0f), yaw90, 2f, 90f, null)
        assertArrayEquals(floatArrayOf(-2f, 0f), r.largeDirection, 1e-6f)
        assertArrayEquals(floatArrayOf(-2f, 0f), r.smallDirection, 1e-6f)
    }

    @Test fun yawAloneStillRotates() {
        val r = WaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), yaw90, null, null, null)
        assertArrayEquals(floatArrayOf(0f, 1f), r.largeDirection, 1e-6f)
        assertArrayEquals(floatArrayOf(-1f, 0f), r.smallDirection, 1e-6f)
    }
}
