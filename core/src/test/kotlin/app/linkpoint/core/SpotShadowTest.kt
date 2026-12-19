package app.linkpoint.core

import app.linkpoint.core.scene.FilamentLightSpec
import app.linkpoint.core.scene.MAX_SPOT_SHADOWS
import app.linkpoint.core.scene.SHADOW_DETAIL_DEFAULT
import app.linkpoint.core.scene.SPOT_SHADOW_DETAIL_MIN
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.selectSpotShadowLights
import app.linkpoint.core.scene.spotShadowPriority
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/**
 * Spot shadow-map assignment (design §6, E-3 spot shadows; pinned official
 * viewer cf58687 — spec-capture browser-task:f45bf288 + raw-read follow-up):
 * the 2 maps, the ≥ 2 gate, spots only, and the projected-pixel-area
 * priority (ported as the `(radius/distance)²` proxy at the doubly-offset
 * point: `position + direction × radius − cameraAt × radius`,
 * `llvovolume.cpp:3342–3350`).
 */
class SpotShadowTest {
    private val cam = Vec3.ZERO

    /** Camera looking down −Z (the at-axis used by every vector below). */
    private val camAt = Vec3(0f, 0f, -1f)
    private val texId = UUID(0x1234L, 0x5678L)

    private fun spot(
        localId: Long,
        position: Vec3,
        radius: Float = 5f,
        direction: Vec3 = Vec3(0f, 0f, -1f),
    ) = FilamentLightSpec(
        localId = localId,
        isSpot = true,
        position = position,
        direction = direction,
        colorR = 1f, colorG = 1f, colorB = 1f,
        intensityCandela = 10f,
        falloff = radius * 1.5f,
        radius = radius,
        spotInner = 0.785f, spotOuter = 0.785f,
        projectionTexture = texId,
    )

    private fun point(localId: Long, position: Vec3, radius: Float = 20f) = FilamentLightSpec(
        localId = localId,
        isSpot = false,
        position = position,
        direction = null,
        colorR = 1f, colorG = 1f, colorB = 1f,
        intensityCandela = 10f,
        falloff = radius * 1.5f,
        radius = radius,
        spotInner = 0f, spotOuter = 0f,
        projectionTexture = null,
    )

    // ---- gate ----

    @Test fun gateOffBelowTwo() {
        val specs = listOf(spot(1, Vec3(0f, 0f, 10f)))
        assertTrue(selectSpotShadowLights(specs, cam, camAt, 0).isEmpty())
        assertTrue(selectSpotShadowLights(specs, cam, camAt, 1).isEmpty())
        assertEquals(SPOT_SHADOW_DETAIL_MIN, 2)
    }

    @Test fun gateOnAtTwoAndAbove() {
        val specs = listOf(spot(1, Vec3(0f, 0f, 10f)))
        assertEquals(setOf(1L), selectSpotShadowLights(specs, cam, camAt, 2))
        assertEquals(setOf(1L), selectSpotShadowLights(specs, cam, camAt, 3))
        assertEquals(SHADOW_DETAIL_DEFAULT, 2)
    }

    // ---- spots only, cap 2 ----

    @Test fun pointLightsNeverWin() {
        // A huge close point light still loses to a small far spot: the
        // viewer's 2 maps are spot maps only (mShadowSpotLight[2]).
        val specs = listOf(point(1, Vec3(1f, 0f, 0f)), spot(2, Vec3(0f, 0f, 50f)))
        assertEquals(setOf(2L), selectSpotShadowLights(specs, cam, camAt, 2))
    }

    @Test fun capIsTwoHighestPriorities() {
        assertEquals(MAX_SPOT_SHADOWS, 2)
        val specs = listOf(
            spot(1, Vec3(0f, 0f, 30f)), // far, low priority
            spot(2, Vec3(0f, 0f, 10f)), // near, high priority
            spot(3, Vec3(0f, 0f, 20f)), // mid
        )
        assertEquals(setOf(2L, 3L), selectSpotShadowLights(specs, cam, camAt, 2))
    }

    @Test fun emptyAndNoSpotsAreEmpty() {
        assertTrue(selectSpotShadowLights(emptyList(), cam, camAt, 2).isEmpty())
        assertTrue(selectSpotShadowLights(listOf(point(1, Vec3.ZERO)), cam, camAt, 2).isEmpty())
    }

    // ---- priority: projected area proxy ----

    @Test fun priorityGoldenAtDoublyOffsetPoint() {
        // Position (0,0,5), radius 5, shining −Z, camera looking −Z:
        // eval = (0,0,5) + (0,0,−5) − (0,0,−1)×5 = (0,0,5), d = 5,
        // priority = (5/5)² = 1.0 exactly.
        assertEquals(1.0, spotShadowPriority(spot(1, Vec3(0f, 0f, 5f)), cam, camAt).toDouble(), 0.001)
    }

    @Test fun closerBeatsFartherAtEqualRadius() {
        val near = spot(1, Vec3(0f, 0f, 10f))
        val mid = spot(2, Vec3(0f, 0f, 20f))
        val far = spot(3, Vec3(0f, 0f, 30f))
        assertTrue(spotShadowPriority(near, cam, camAt) > spotShadowPriority(far, cam, camAt))
        assertEquals(setOf(1L, 2L), selectSpotShadowLights(listOf(far, mid, near), cam, camAt, 2))
    }

    @Test fun biggerBeatsSmallerAtEqualDistance() {
        val big = spot(1, Vec3(0f, 0f, 20f), radius = 10f)
        val small = spot(2, Vec3(0f, 0f, 20f), radius = 2f)
        assertTrue(spotShadowPriority(big, cam, camAt) > spotShadowPriority(small, cam, camAt))
    }

    @Test fun doubleOffsetDecides() {
        // Same position (10,0,0), same radius 2, camera looking −Z. The two
        // offsets: shining −X → eval (8,0,2), d = √68, priority 4/68;
        // shining −Z → the offsets cancel, eval (10,0,0), d = 10, priority
        // 0.04 exactly; shining +X → eval (12,0,2), d = √148, priority
        // 4/148. The −Z case pinning eval to the light position is the
        // double-offset rule showing: without the camera-at pull-back it
        // would score (2/√104)² instead.
        val towards = spot(1, Vec3(10f, 0f, 0f), radius = 2f, direction = Vec3(-1f, 0f, 0f))
        val sideways = spot(2, Vec3(10f, 0f, 0f), radius = 2f, direction = Vec3(0f, 0f, -1f))
        val away = spot(3, Vec3(10f, 0f, 0f), radius = 2f, direction = Vec3(1f, 0f, 0f))
        assertEquals(4.0 / 68.0, spotShadowPriority(towards, cam, camAt).toDouble(), 0.0001)
        assertEquals(0.04, spotShadowPriority(sideways, cam, camAt).toDouble(), 0.0001)
        assertEquals(4.0 / 148.0, spotShadowPriority(away, cam, camAt).toDouble(), 0.0001)
        assertEquals(setOf(1L, 2L), selectSpotShadowLights(listOf(away, sideways, towards), cam, camAt, 2))
    }

    @Test fun tiesKeepInputOrder() {
        // Three identical spots: the stable sort keeps the first two in
        // input order, matching the viewer's insertion sort.
        val specs = listOf(
            spot(5, Vec3(0f, 0f, 10f)),
            spot(6, Vec3(0f, 0f, 10f)),
            spot(7, Vec3(0f, 0f, 10f)),
        )
        assertEquals(setOf(5L, 6L), selectSpotShadowLights(specs, cam, camAt, 2))
    }

    @Test fun radiusZeroScoresZero() {
        val zero = spot(1, Vec3(0f, 0f, 1f), radius = 0f)
        assertEquals(0f, spotShadowPriority(zero, cam, camAt), 0f)
        // Three candidates, cap 2: the zero-radius spot scores 0 and is out.
        val normal = spot(2, Vec3(0f, 0f, 50f))
        val nearer = spot(3, Vec3(0f, 0f, 10f))
        assertEquals(setOf(2L, 3L), selectSpotShadowLights(listOf(zero, normal, nearer), cam, camAt, 2))
    }

    @Test fun cameraOnEvalPointIsFinite() {
        // Spot at the origin, radius 5, shining −Z, camera at the origin
        // looking −Z: eval = (0,0,0) + (0,0,−5) − (0,0,−1)×5 = (0,0,0),
        // so distance clamps to 0.001 and priority is (5/0.001)² — finite,
        // not infinite/NaN.
        val s = spot(1, Vec3(0f, 0f, 0f), radius = 5f)
        val p = spotShadowPriority(s, Vec3(0f, 0f, 0f), camAt)
        assertTrue(p.isFinite())
        // 0.001f is not exactly 0.001 in float32, so allow a small slack.
        assertEquals(25_000_000.0, p.toDouble(), 10.0)
    }
}
