package app.linkpoint.core

import app.linkpoint.core.scene.MeshLod
import org.junit.Assert.*
import org.junit.Test

/** Pins the mesh LOD policy (design §6, session 235): viewer getDetailFromTan thresholds. */
class MeshLodTest {
    // Radius 1, lodFactor 1: tan = 1/distance.

    @Test fun closestIsHighestDetail() {
        assertEquals(3, MeshLod.selectDetail(1f, 1f))
        assertEquals(3, MeshLod.selectDetail(4f, 1f)) // tan 0.25 > 0.24
        assertEquals("high_lod", MeshLod.selectLodName(4f, 1f))
    }

    @Test fun thresholdsStepDownWithDistance() {
        assertEquals(2, MeshLod.selectDetail(4.2f, 1f)) // tan 0.238 -> 0.24
        assertEquals(2, MeshLod.selectDetail(15f, 1f)) // tan 0.0667 -> 0.07
        assertEquals(1, MeshLod.selectDetail(16f, 1f)) // tan 0.0625 -> 0.06
        assertEquals(1, MeshLod.selectDetail(16.7f, 1f)) // tan 0.0599 -> 0.06
        assertEquals(0, MeshLod.selectDetail(100f, 1f)) // tan 0.01
        assertEquals("lowest_lod", MeshLod.selectLodName(100f, 1f))
    }

    @Test fun roundingToHundredthsMovesTheBoundary() {
        // tan 0.0345 rounds to 0.03 (detail 0); tan 0.0357 rounds to 0.04 (detail 1).
        assertEquals(0, MeshLod.selectDetail(29f, 1f))
        assertEquals(1, MeshLod.selectDetail(28f, 1f))
        // tan 0.0625 rounds to 0.06 (detail 1), not 0.07 (detail 2).
        assertEquals(1, MeshLod.selectDetail(16f, 1f))
    }

    @Test fun lodFactorScalesTheApparentAngle() {
        // Same object at 8 m: factor 1 -> tan 0.125 (detail 2); factor 2 -> tan 0.25 (detail 3).
        assertEquals(2, MeshLod.selectDetail(8f, 1f, 1f))
        assertEquals(3, MeshLod.selectDetail(8f, 1f, 2f))
        assertEquals(0, MeshLod.selectDetail(8f, 1f, 0.1f)) // tan 0.0125 -> 0.01
    }

    @Test fun radiusScalesTheApparentAngle() {
        // A 10 m object at 40 m subtends tan 0.25 (detail 3); a 1 m object there is detail 0.
        assertEquals(3, MeshLod.selectDetail(40f, 10f))
        assertEquals(0, MeshLod.selectDetail(40f, 1f))
    }

    @Test fun degenerateInputsAreSafe() {
        assertEquals(3, MeshLod.selectDetail(0f, 1f)) // camera inside the object
        assertEquals(3, MeshLod.selectDetail(-5f, 1f))
        assertEquals(3, MeshLod.selectDetail(Float.NaN, 1f))
        assertEquals(0, MeshLod.selectDetail(10f, 0f)) // zero radius subtends nothing
        assertEquals(0, MeshLod.selectDetail(10f, -1f))
        assertEquals(0, MeshLod.selectDetail(1f, 1f, 0f)) // factor clamped to 0.01: tan 0.01
        assertEquals(0, MeshLod.selectDetail(1f, 1f, -3f))
    }

    @Test fun lodNamesMapDetailToHeaderKeys() {
        assertEquals("lowest_lod", MeshLod.lodName(0))
        assertEquals("low_lod", MeshLod.lodName(1))
        assertEquals("medium_lod", MeshLod.lodName(2))
        assertEquals("high_lod", MeshLod.lodName(3))
        assertEquals("lowest_lod", MeshLod.lodName(-1)) // clamped
        assertEquals("high_lod", MeshLod.lodName(99))
    }

    @Test fun defaultsMatchTheViewer() {
        assertEquals(1.0f, MeshLod.DEFAULT_LOD_FACTOR, 0f)
        assertArrayEquals(floatArrayOf(0.03f, 0.06f, 0.24f, 3.0f), MeshLod.DETAIL_THRESHOLDS, 0f)
    }

    @Test fun detailFromNameResolvesHeaderKeys() {
        assertEquals(0, MeshLod.detailFromName("lowest_lod"))
        assertEquals(1, MeshLod.detailFromName("low_lod"))
        assertEquals(2, MeshLod.detailFromName("medium_lod"))
        assertEquals(3, MeshLod.detailFromName("high_lod"))
        assertNull(MeshLod.detailFromName(null))
        assertNull(MeshLod.detailFromName("unknown_lod"))
    }

    @Test fun hysteresisPreventsThresholdOscillation() {
        // Around 0.24 threshold (detail 2 <-> 3, radius 1, lodFactor 1):
        // 10% band is [0.216, 0.264].
        // Stepping down from 3: at dist 4.2m (tan 0.238), raw detail is 2, but hysteresis holds 3.
        assertEquals(2, MeshLod.selectDetail(4.2f, 1f))
        assertEquals(3, MeshLod.selectDetail(4.2f, 1f, currentDetail = 3))
        assertEquals("high_lod", MeshLod.selectLodName(4.2f, 1f, currentLod = "high_lod"))
        // Past 10% below (dist 4.8m -> tan 0.208 < 0.216): steps down to 2.
        assertEquals(2, MeshLod.selectDetail(4.8f, 1f, currentDetail = 3))
        assertEquals("medium_lod", MeshLod.selectLodName(4.8f, 1f, currentLod = "high_lod"))

        // Stepping up from 2: at dist 4.0m (tan 0.25), raw detail is 3, but hysteresis holds 2.
        assertEquals(3, MeshLod.selectDetail(4.0f, 1f))
        assertEquals(2, MeshLod.selectDetail(4.0f, 1f, currentDetail = 2))
        assertEquals("medium_lod", MeshLod.selectLodName(4.0f, 1f, currentLod = "medium_lod"))
        // Past 10% above (dist 3.5m -> tan 0.286 > 0.264): steps up to 3.
        assertEquals(3, MeshLod.selectDetail(3.5f, 1f, currentDetail = 2))
        assertEquals("high_lod", MeshLod.selectLodName(3.5f, 1f, currentLod = "medium_lod"))

        // Around 0.06 threshold (detail 1 <-> 2): 10% band is [0.054, 0.066].
        // Oscillating between dist 15.5m (tan 0.0645) and 17.5m (tan 0.0571) stays stable.
        var lod = MeshLod.selectLodName(15.5f, 1f, currentLod = "low_lod")
        assertEquals("low_lod", lod)
        lod = MeshLod.selectLodName(17.5f, 1f, currentLod = lod)
        assertEquals("low_lod", lod)
        lod = MeshLod.selectLodName(14.5f, 1f, currentLod = lod) // tan 0.069 > 0.066 -> step up
        assertEquals("medium_lod", lod)
        lod = MeshLod.selectLodName(17.5f, 1f, currentLod = lod) // tan 0.0571 >= 0.054 -> holds medium_lod
        assertEquals("medium_lod", lod)
        lod = MeshLod.selectLodName(20.0f, 1f, currentLod = lod) // tan 0.050 < 0.054 -> steps down
        assertEquals("low_lod", lod)
    }
}
