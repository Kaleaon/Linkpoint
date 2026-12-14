package app.linkpoint.core

import app.linkpoint.core.env.Env
import app.linkpoint.core.env.EnvironmentSelection
import app.linkpoint.core.env.KnownSkies
import app.linkpoint.core.env.RegionEnvironment
import app.linkpoint.core.env.resolveEnvironment
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Fixed sky (design §6, W-5; session 218). Pins the known-sky asset ids, the selection
 * enum values and the fallback rule (the viewer's `getSelectedEnvironmentInstance`,
 * llenvironment.cpp:1472-1480, cf58687), and the no-blender rule: a fixed environment samples
 * the same sky/water at any time. The session-level transitions (install / clear / the fixed
 * sky surviving region fetches) are covered by the ViewerSession tests below; the settings-asset
 * fetch for a known sky is still open (ViewerAsset cap parameter unverified — design §6).
 */
class FixedEnvironmentTest {

    @Test fun knownSkyIdsMatchTheViewer() {
        assertEquals(UUID.fromString("01e41537-ff51-2f1f-8ef7-17e4df760bfb"), KnownSkies.SUNRISE)
        assertEquals(UUID.fromString("c46226b4-0e43-5a56-9708-d27ca1df3292"), KnownSkies.MIDDAY)
        assertEquals(UUID.fromString("6c83e853-e7f8-cad7-8ee6-5f31c453721c"), KnownSkies.LEGACY_MIDDAY)
        assertEquals(UUID.fromString("084e26cd-a900-28e8-08d0-64a9de5c15e2"), KnownSkies.SUNSET)
        assertEquals(UUID.fromString("8a01b97a-cb20-c1ea-ac63-f7ea84ad0090"), KnownSkies.MIDNIGHT)
    }

    @Test fun selectionValuesMatchTheViewer() {
        assertEquals(0, EnvironmentSelection.EDIT.value)
        assertEquals(1, EnvironmentSelection.LOCAL.value)
        assertEquals(2, EnvironmentSelection.PUSH.value)
        assertEquals(3, EnvironmentSelection.PARCEL.value)
        assertEquals(4, EnvironmentSelection.REGION.value)
        assertEquals(5, EnvironmentSelection.DEFAULT.value)
        assertEquals(-1, EnvironmentSelection.CURRENT)
        assertEquals(-2, EnvironmentSelection.NONE)
        assertEquals(EnvironmentSelection.LOCAL, EnvironmentSelection.fromValue(1))
        assertNull(EnvironmentSelection.fromValue(6))
        assertNull(EnvironmentSelection.fromValue(-1))
    }

    @Test fun resolveFallsThroughToDefault() {
        val def = RegionEnvironment.FALLBACK
        val region = RegionEnvironment.fixed(Env.DEFAULT_SKY, Env.DEFAULT_WATER)
        // LOCAL selected but no local slot: falls through to the region slot, then DEFAULT.
        assertSame(region, resolveEnvironment(EnvironmentSelection.LOCAL, mapOf(EnvironmentSelection.REGION to region, EnvironmentSelection.DEFAULT to def)))
        assertSame(def, resolveEnvironment(EnvironmentSelection.LOCAL, mapOf(EnvironmentSelection.DEFAULT to def)))
        // The selected slot wins when present.
        assertSame(region, resolveEnvironment(EnvironmentSelection.REGION, mapOf(EnvironmentSelection.LOCAL to def, EnvironmentSelection.REGION to region, EnvironmentSelection.DEFAULT to def)))
        // Nothing anywhere: no environment (the caller falls back to FALLBACK itself).
        assertNull(resolveEnvironment(EnvironmentSelection.REGION, emptyMap()))
    }

    @Test fun fixedSampleIgnoresTime() {
        val sky = Env.normalizeSky(mapOf("sunlight_color" to listOf(0.9, 0.8, 0.7)))
        val fixed = RegionEnvironment.fixed(sky, Env.DEFAULT_WATER)
        assertTrue(fixed.isFixed)
        assertFalse(fixed.estimated)
        val early = fixed.sample(0.0)
        val late = fixed.sample(100_000.0)
        assertSame(sky, early.sky)
        assertSame(sky, late.sky)
        assertSame(Env.DEFAULT_WATER, early.water)
        assertSame(Env.DEFAULT_WATER, late.water)
        // No day cycle to blend from: no cross-fade on a fixed sky.
        assertEquals(0.0, early.skyBlend, 0.0)
        assertEquals(0.0, early.waterBlend, 0.0)
        assertEquals(0.0, late.skyBlend, 0.0)
        assertEquals(0.0, late.waterBlend, 0.0)
    }

    @Test fun fixedAssetIdRoundTrips() {
        assertNull(RegionEnvironment.fixed(Env.DEFAULT_SKY, Env.DEFAULT_WATER).fixedAssetId)
        assertEquals(
            KnownSkies.SUNSET,
            RegionEnvironment.fixed(Env.DEFAULT_SKY, Env.DEFAULT_WATER, KnownSkies.SUNSET).fixedAssetId,
        )
    }

    @Test fun sessionInstallsAndClearsAFixedSky() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val s = ViewerSession(FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }, scope)
            assertEquals(EnvironmentSelection.REGION, s.environmentSelection.value)
            assertFalse(s.environment.value.isFixed)
            assertNull(s.fixedSkyAssetId.value)

            val sky = Env.normalizeSky(mapOf("ambient" to listOf(0.4, 0.3, 0.2)))
            s.setFixedEnvironment(sky, Env.DEFAULT_WATER, KnownSkies.SUNRISE)
            assertEquals(EnvironmentSelection.LOCAL, s.environmentSelection.value)
            assertTrue(s.environment.value.isFixed)
            assertSame(sky, s.environment.value.sample(0.0).sky)
            assertSame(sky, s.environment.value.sample(50_000.0).sky)
            assertEquals(KnownSkies.SUNRISE, s.fixedSkyAssetId.value)

            s.clearFixedEnvironment()
            assertEquals(EnvironmentSelection.REGION, s.environmentSelection.value)
            assertFalse(s.environment.value.isFixed)
            assertSame(RegionEnvironment.FALLBACK, s.environment.value)
            assertNull(s.fixedSkyAssetId.value)

            // Re-installing after a clear works (the menu applies a new preset the same way).
            s.setFixedEnvironment(Env.DEFAULT_SKY, Env.DEFAULT_WATER)
            assertEquals(EnvironmentSelection.LOCAL, s.environmentSelection.value)
            assertNull(s.fixedSkyAssetId.value)
        } finally {
            scope.cancel()
        }
    }
}
