package app.linkpoint.core

import app.linkpoint.core.env.Env
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

/**
 * The one scene light (design §6, all-effects audit E-1; pinned official viewer
 * `cf58687`, `indra/llinventory/llsettingssky.cpp:1352-1384` `getLightDirection` /
 * `getLightDiffuse` + `pipeline.cpp` `setupHWLights`): there is NO second directional
 * light — the sun when it is up, the moon when only it is up, straight down and
 * black when neither body is up. The pre-E-1 trunk used the below-horizon moon
 * direction and a 0.001× moon diffuse in the neither-up case.
 */
class SceneLightTest {
    private val up = doubleArrayOf(0.3, 0.2, 0.9)
    private val down = doubleArrayOf(0.3, 0.2, -0.9)

    private fun near(what: String, expected: DoubleArray, actual: DoubleArray, eps: Double = 1e-9) {
        assertEquals("$what length", expected.size, actual.size)
        for (i in expected.indices) assertTrue("$what[$i]: expected ${expected[i]} got ${actual[i]}", abs(expected[i] - actual[i]) <= eps)
    }

    private fun norm(v: DoubleArray): DoubleArray {
        val n = kotlin.math.sqrt(v.sumOf { it * it })
        return DoubleArray(3) { v[it] / n }
    }

    @Test fun sunUpTakesSunDirectionAndDiffuse() {
        val st = Env.skyState(Env.DEFAULT_SKY, up, down)
        assertTrue(st.sunUp)
        assertFalse(st.moonUp)
        near("lightDirection", norm(up), st.lightDirection)
        near("lightDiffuse", st.sunDiffuse, st.lightDiffuse)
        assertTrue("daylight should be bright", st.lightDiffuse.sum() > 1.0)
    }

    @Test fun moonOnlyTakesMoonDirectionAndDiffuse() {
        val st = Env.skyState(Env.DEFAULT_SKY, down, up)
        assertFalse(st.sunUp)
        assertTrue(st.moonUp)
        near("lightDirection", norm(up), st.lightDirection)
        near("lightDiffuse", st.moonDiffuse, st.lightDiffuse)
        // Moon diffuse is the attenuated sunlight × moon brightness (0.5 default).
        near("moonDiffuse", DoubleArray(3) { st.sunDiffuse[it] * 0.5 }, st.moonDiffuse, 1e-9)
        assertTrue("moonlight should be dimmer than sunlight", st.lightDiffuse.sum() < st.sunDiffuse.sum())
    }

    @Test fun neitherUpIsStraightDownAndBlack() {
        val st = Env.skyState(Env.DEFAULT_SKY, down, down)
        assertFalse(st.sunUp)
        assertFalse(st.moonUp)
        near("lightDirection", doubleArrayOf(0.0, 0.0, -1.0), st.lightDirection)
        near("lightDiffuse", doubleArrayOf(0.0, 0.0, 0.0), st.lightDiffuse)
        assertEquals(0.0, st.sunMoonGlowFactor, 0.0)
    }

    @Test fun sunWinsWhenBothAreUp() {
        val st = Env.skyState(Env.DEFAULT_SKY, up, up)
        assertTrue(st.sunUp && st.moonUp)
        near("lightDirection", norm(up), st.lightDirection)
        near("lightDiffuse", st.sunDiffuse, st.lightDiffuse)
    }

    @Test fun defaultSkyLightIsTheSun() {
        val st = Env.skyState(Env.DEFAULT_SKY)
        assertTrue(st.sunUp)
        near("lightDiffuse", st.sunDiffuse, st.lightDiffuse)
    }
}
