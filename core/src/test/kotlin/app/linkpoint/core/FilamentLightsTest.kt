package app.linkpoint.core

import app.linkpoint.core.scene.FilamentLightSpec
import app.linkpoint.core.scene.LightCandidate
import app.linkpoint.core.scene.LightImageParams
import app.linkpoint.core.scene.LightParams
import app.linkpoint.core.scene.NearbyLight
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.filamentIntensityCandela
import app.linkpoint.core.scene.resolveFilamentLights
import app.linkpoint.core.scene.selectNearbyLights
import app.linkpoint.core.scene.spotConeAngles
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import kotlin.math.PI

/**
 * Filament-side mapping of the nearby punctual lights (design §6, E-3
 * renderer remainder): candela calibration, spot direction (−Z after the
 * render rotation), spot cone from the projection fov, render-time skips,
 * and the 256 synced-entity cap.
 */
class FilamentLightsTest {
    private val cam = Vec3.ZERO
    private val params = LightParams(1f, 1f, 1f, 1f, 10f, 0.75f, 0f)
    private val texId = UUID(0x1234L, 0x5678L)

    private fun nearby(
        localId: Long,
        x: Float = 0f,
        params: LightParams = this.params,
        distance: Float = 0f,
        rotation: Quat = Quat.IDENTITY,
        lightImage: LightImageParams? = null,
    ) = NearbyLight(localId, Vec3(x, 0f, 0f), params, distance, rotation, lightImage)

    // ---- candela calibration (viewer value at half the influence size) ----

    @Test fun candelaGoldenCtorDefaults() {
        // 3.25 × dist_atten(0.5, 0.375) × 0.64 × 10² × 1 = 55.008264…
        assertEquals(55.008, filamentIntensityCandela(params).toDouble(), 0.01)
    }

    @Test fun candelaGoldenFalloffZero() {
        // dist_atten(0.5, 0) = 0.5 → 3.25 × 0.5 × 0.64 × 100 = 104.0 exactly.
        assertEquals(104.0, filamentIntensityCandela(params.copy(falloff = 0f)).toDouble(), 0.001)
    }

    @Test fun candelaGoldenFalloffMax() {
        // dist_atten(0.5, 1.0) = 0.125 → 3.25 × 0.125 × 0.64 × 100 = 26.0 exactly.
        assertEquals(26.0, filamentIntensityCandela(params.copy(falloff = 2f)).toDouble(), 0.001)
    }

    @Test fun candelaScalesWithRadiusSquaredAndIntensity() {
        // Half intensity, half radius: 55.008 × 0.25 × 0.5 = 6.876…
        val p = params.copy(radius = 5f, intensity = 0.5f)
        assertEquals(6.876, filamentIntensityCandela(p).toDouble(), 0.01)
    }

    @Test fun candelaZeroAtRadiusZero() {
        assertEquals(0f, filamentIntensityCandela(params.copy(radius = 0f)), 0f)
    }

    // ---- spot cone ----

    @Test fun coneOuterIsFovOverTwoInnerEqualsOuter() {
        val (inner, outer) = spotConeAngles(LightImageParams(texId, PI.toFloat() / 2f, 0f, 0f))
        assertEquals((PI / 4).toFloat(), outer, 0.001f)
        assertEquals(outer, inner, 0f)
    }

    @Test fun coneFollowsFov() {
        val (_, outer) = spotConeAngles(LightImageParams(texId, PI.toFloat() / 3f, 0f, 0f))
        assertEquals((PI / 6).toFloat(), outer, 0.001f)
    }

    @Test fun coneClampsToFilamentRange() {
        val (_, zeroOuter) = spotConeAngles(LightImageParams(texId, 0f, 0f, 0f))
        assertEquals(0.00873f, zeroOuter, 0.00001f)
        val (_, wideOuter) = spotConeAngles(LightImageParams(texId, PI.toFloat(), 0f, 0f))
        assertEquals(PI.toFloat() / 2f, wideOuter, 0.001f)
    }

    @Test fun coneNullImageUsesCtorDefaultFov() {
        val (_, outer) = spotConeAngles(null)
        assertEquals((PI / 4).toFloat(), outer, 0.001f)
    }

    // ---- resolve: point ----

    @Test fun pointSpecCarriesPositionColorAndFalloff() {
        val spec = resolveFilamentLights(listOf(nearby(1, x = 3f))).single()
        assertFalse(spec.isSpot)
        assertEquals(Vec3(3f, 0f, 0f), spec.position)
        assertEquals(1f, spec.colorR, 0f)
        assertEquals(15f, spec.falloff, 0f) // size = radius × 1.5
        assertEquals(10f, spec.radius, 0f)
        assertEquals(55.008, spec.intensityCandela.toDouble(), 0.01)
        assertNull(spec.direction)
        assertEquals(0f, spec.spotInner, 0f)
        assertEquals(0f, spec.spotOuter, 0f)
        assertNull(spec.projectionTexture)
    }

    // ---- resolve: spot ----

    @Test fun spotDirectionIsPrimMinusZAfterRotation() {
        val image = LightImageParams(texId, PI.toFloat() / 2f, 0f, 0f)
        val identity = resolveFilamentLights(listOf(nearby(1, lightImage = image))).single()
        assertTrue(identity.isSpot)
        assertEquals(Vec3(0f, 0f, -1f), identity.direction!!)
        assertEquals((PI / 4).toFloat(), identity.spotOuter, 0.001f)
        assertEquals(identity.spotOuter, identity.spotInner, 0f)
        assertEquals(texId, identity.projectionTexture)
        // 90° about Y: (0,0,−1) → (−1,0,0).
        val rotY = Quat(0f, 0.70710678f, 0f, 0.70710678f)
        val turned = resolveFilamentLights(listOf(nearby(2, rotation = rotY, lightImage = image))).single()
        assertEquals(-1f, turned.direction!!.x, 0.001f)
        assertEquals(0f, turned.direction.y, 0.001f)
        assertEquals(0f, turned.direction.z, 0.001f)
        // Rotation about Z leaves −Z alone.
        val rotZ = Quat.aroundZ(PI.toFloat() / 2f)
        val spun = resolveFilamentLights(listOf(nearby(3, rotation = rotZ, lightImage = image))).single()
        assertEquals(Vec3(0f, 0f, -1f), spun.direction!!)
    }

    @Test fun spotWithoutTextureIsAPoint() {
        // isSpotlight needs a non-null texture id; a zero-UUID image block is not a spot.
        val image = LightImageParams(UUID(0, 0), PI.toFloat() / 2f, 0f, 0f)
        val spec = resolveFilamentLights(listOf(nearby(1, lightImage = image))).single()
        assertFalse(spec.isSpot)
        assertNull(spec.direction)
        assertNull(spec.projectionTexture)
    }

    // ---- render-time skips ----

    @Test fun radiusZeroLightIsNotSynced() {
        // Selection keeps a radius-0 light (no radius check in calc_light_dist);
        // the renderer skips it (viewer skips s ≤ 0.001 at render time).
        val near = selectNearbyLights(
            listOf(LightCandidate(1, Vec3(5f, 0f, 0f), params.copy(radius = 0f))),
            cam,
            farClip = 128f,
            deferred = true,
        )
        assertEquals(1, near.size)
        assertTrue(resolveFilamentLights(near).isEmpty())
    }

    @Test fun blackLightIsNotSynced() {
        val black = params.copy(colorR = 0f, colorG = 0f, colorB = 0f)
        assertTrue(resolveFilamentLights(listOf(nearby(1, params = black))).isEmpty())
    }

    @Test fun zeroIntensityLightIsNotSynced() {
        assertTrue(resolveFilamentLights(listOf(nearby(1, params = params.copy(intensity = 0f)))).isEmpty())
    }

    // ---- cap + selection integration ----

    @Test fun syncedSetCapsAt256ClosestFirst() {
        val many = (1L..300L).map { nearby(it, x = it.toFloat(), distance = it.toFloat()) }
        val specs = resolveFilamentLights(many)
        assertEquals(256, specs.size)
        assertEquals((1L..256L).toList(), specs.map { it.localId })
    }

    @Test fun selectionCarriesRotationAndImageThrough() {
        val image = LightImageParams(texId, PI.toFloat() / 3f, 0f, 0f)
        val rotY = Quat(0f, 0.70710678f, 0f, 0.70710678f)
        val near = selectNearbyLights(
            listOf(LightCandidate(7, Vec3(4f, 0f, 0f), params, rotation = rotY, lightImage = image)),
            cam,
            farClip = 128f,
            deferred = true,
        )
        val spec = resolveFilamentLights(near).single()
        assertEquals(7L, spec.localId)
        assertEquals(-1f, spec.direction!!.x, 0.001f)
        assertEquals((PI / 6).toFloat(), spec.spotOuter, 0.001f)
        assertEquals(texId, spec.projectionTexture)
    }
}
