package app.linkpoint.core

import app.linkpoint.core.env.DynamicCubemap
import app.linkpoint.core.env.WaterGlint
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * PBR water glint (design §6, water bullet; session 249, E-4). Pins the
 * CPU side of the GGX `pbrPunctual` port (`class1/deferred/
 * deferredUtil.glsl:457-517`, called from `class3/environment/waterF.glsl:
 * 321`): the x2 bind, the probe mip level, the WATER_SPECULAR colour, the
 * distance-flattened punctual normal, and the GGX spec term itself.
 * Expected values are hand-computed and cross-checked against an
 * independent Python implementation of the same formulas.
 */
class WaterGlintTest {

    @Test fun roughnessIsTwiceTheSetting() {
        // lldrawpoolwater.cpp:254 — fmaxf(0, blurMultiplier) * 2; the
        // default water setting is blurMultiplier 0.04 -> 0.08.
        assertEquals(0.08, WaterGlint.glintRoughness(0.04), 1e-12)
        assertEquals(0.0, WaterGlint.glintRoughness(0.0), 1e-12)
        assertEquals(1.0, WaterGlint.glintRoughness(0.5), 1e-12)
    }

    @Test fun roughnessClampsNegativeAndAboveOne() {
        // The viewer bind has no upper clamp; the trunk clamps the
        // effective roughness to [0, 1] for the probe-lod computation.
        assertEquals(0.0, WaterGlint.glintRoughness(-1.0), 1e-12)
        assertEquals(1.0, WaterGlint.glintRoughness(0.6), 1e-12)
        assertEquals(1.0, WaterGlint.glintRoughness(2.0), 1e-12)
    }

    @Test fun probeLodIsRoughnessTimesMaxLevel() {
        // reflectionProbeF.glsl:749 — lod = (1-gloss)*reflection_lods,
        // 1-gloss = roughness; the trunk cubemap has 7 levels, max level 6.
        assertEquals(7, DynamicCubemap.levelsFor())
        assertEquals(7, DynamicCubemap.levelsFor(64))
        assertEquals(1, DynamicCubemap.levelsFor(1))
        assertEquals(0.48, WaterGlint.probeLod(0.08, 7), 1e-12)
        assertEquals(0.0, WaterGlint.probeLod(0.0, 7), 1e-12)
        assertEquals(6.0, WaterGlint.probeLod(1.0, 7), 1e-12)
        assertEquals(0.0, WaterGlint.probeLod(0.5, 1), 1e-12)
    }

    @Test fun specularIsScaledLightColour() {
        // WATER_SPECULAR <- light_diffuse, normalised then scaled by
        // 1.5 + 6*ground_proj_sq: 1.5x overhead, 7.5x at the horizon.
        val sun = doubleArrayOf(0.7342, 0.7815, 0.8999)
        assertArrayEquals(
            doubleArrayOf(0.78672, 0.83740, 0.96427),
            WaterGlint.waterSpecular(sun, doubleArrayOf(0.0, 0.0, 1.0)),
            1e-4,
        )
        assertArrayEquals(
            doubleArrayOf(3.93360, 4.18702, 4.82137),
            WaterGlint.waterSpecular(sun, doubleArrayOf(1.0, 0.0, 0.0)),
            1e-4,
        )
    }

    @Test fun zeroLightStaysZero() {
        // light_diffuse.normalize() returns 0 for a zero colour, so the
        // viewer skips the scaling entirely.
        assertArrayEquals(
            doubleArrayOf(0.0, 0.0, 0.0),
            WaterGlint.waterSpecular(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0)),
            0.0,
        )
    }

    @Test fun punctualNormalFlattensWithDistanceAtGrazing() {
        // waterF.glsl:321 — wavef + up*max(dist,32)/32*(1-vdu); grazing
        // (viewDirZ 0) at 64 m: factor 2 on a tilted normal.
        assertArrayEquals(
            doubleArrayOf(0.20953, 0.0, 0.97780),
            WaterGlint.punctualNormal(doubleArrayOf(0.6, 0.0, 0.8), 64.0, 0.0),
            1e-4,
        )
    }

    @Test fun punctualNormalIsUnchangedOverhead() {
        // Overhead vdu = 1, so (1-vdu) = 0 and the normal is untouched.
        assertArrayEquals(
            doubleArrayOf(0.6, 0.0, 0.8),
            WaterGlint.punctualNormal(doubleArrayOf(0.6, 0.0, 0.8), 10.0, 1.0),
            1e-12,
        )
    }

    @Test fun ggxSpecOverheadSmooth() {
        // n = v = l = +Z, roughness 0.08, white specular: the GGX peak.
        // D = 1/(pi*alpha^4)... precisely 7771.24, spec = D/4 = 1942.81.
        val p = WaterGlint.pbrPunctualSpec(
            doubleArrayOf(1.0, 1.0, 1.0),
            0.08,
            doubleArrayOf(0.0, 0.0, 1.0),
            doubleArrayOf(0.0, 0.0, 1.0),
            doubleArrayOf(0.0, 0.0, 1.0),
        )
        assertEquals(1.0, p.nl, 1e-12)
        assertArrayEquals(doubleArrayOf(1942.8094, 1942.8094, 1942.8094), p.spec, 0.01)
    }

    @Test fun ggxSpecRough() {
        // Roughness 1.0, mid-grey specular: D = 1/pi, F = 0.5, G = 1.
        val p = WaterGlint.pbrPunctualSpec(
            doubleArrayOf(0.5, 0.5, 0.5),
            1.0,
            doubleArrayOf(0.0, 0.0, 1.0),
            doubleArrayOf(0.0, 0.0, 1.0),
            doubleArrayOf(0.0, 0.0, 1.0),
        )
        assertEquals(1.0, p.nl, 1e-12)
        assertArrayEquals(doubleArrayOf(0.039789, 0.039789, 0.039789), p.spec, 1e-6)
    }

    @Test fun ggxSpecAngled() {
        // Non-trivial angles: view 30 degrees off the normal, light
        // overhead, roughness 0.08 — the lobe is far off-peak.
        val p = WaterGlint.pbrPunctualSpec(
            doubleArrayOf(0.8, 0.7, 0.6),
            0.08,
            doubleArrayOf(0.0, 0.0, 1.0),
            doubleArrayOf(0.5, 0.0, 0.8660254),
            doubleArrayOf(0.0, 0.0, 1.0),
        )
        assertEquals(1.0, p.nl, 1e-12)
        assertArrayEquals(doubleArrayOf(0.000670, 0.000586, 0.000503), p.spec, 1e-6)
    }

    @Test fun roughnessFloorApplies() {
        // deferredUtil.glsl:468 — perceptualRoughness is floored at 8/255
        // so highlights never fall off polished surfaces entirely.
        val floored = WaterGlint.pbrPunctualSpec(
            doubleArrayOf(1.0, 1.0, 1.0),
            0.0,
            doubleArrayOf(0.0, 0.0, 1.0),
            doubleArrayOf(0.0, 0.0, 1.0),
            doubleArrayOf(0.0, 0.0, 1.0),
        )
        val atFloor = WaterGlint.pbrPunctualSpec(
            doubleArrayOf(1.0, 1.0, 1.0),
            8.0 / 255.0,
            doubleArrayOf(0.0, 0.0, 1.0),
            doubleArrayOf(0.0, 0.0, 1.0),
            doubleArrayOf(0.0, 0.0, 1.0),
        )
        assertArrayEquals(atFloor.spec, floored.spec, 1e-12)
    }
}
