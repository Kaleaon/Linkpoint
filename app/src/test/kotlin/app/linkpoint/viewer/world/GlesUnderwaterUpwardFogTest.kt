package app.linkpoint.viewer.world

import app.linkpoint.viewer.world.gles.GlesShaderCatalog
import app.linkpoint.viewer.world.gles.GlesShaderProgramId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

/**
 * Verifies that GLES world fragment shaders (`PRIM_LIT`, `RIGGED_MESH`, `TERRAIN`, `PRIM_UNLIT`)
 * attenuate above-water fragments viewed from an underwater camera (`uCameraPos.z <= uWaterHeight`
 * and `vWorldPos.z > uWaterHeight`) with sky fog over the air segment and `applyWaterFog` over
 * the underwater ray segment in both ES 3.0 and ES 2.0.
 */
class GlesUnderwaterUpwardFogTest {
    private val worldPrograms =
        listOf(
            GlesShaderProgramId.PRIM_LIT,
            GlesShaderProgramId.RIGGED_MESH,
            GlesShaderProgramId.TERRAIN,
            GlesShaderProgramId.PRIM_UNLIT,
        )

    private fun extractUnderwaterUpwardElseBranch(
        fs: String,
        label: String,
    ): String {
        val aboveWaterMarker = "else if (uCameraPos.z > uWaterHeight) {"
        val aboveStart = fs.indexOf(aboveWaterMarker)
        assertTrue("$label must contain above-water branch", aboveStart >= 0)

        val elseMarker = "} else {"
        val elseStart = fs.indexOf(elseMarker, aboveStart)
        assertTrue("$label must contain underwater-to-above-water else branch", elseStart > aboveStart)

        val bodyStart = elseStart + elseMarker.length
        val bodyEnd = fs.indexOf("}", bodyStart)
        assertTrue("$label underwater-to-above-water else branch must close cleanly", bodyEnd > bodyStart)
        return fs.substring(bodyStart, bodyEnd)
    }

    @Test
    fun allWorldShadersApplyAirAndWaterFogInUnderwaterUpwardBranchForEs3AndEs2() {
        for (program in worldPrograms) {
            for (useEs3 in listOf(true, false)) {
                val q = if (useEs3) "highp" else "HIGHP"
                val label = "${program.name} ${if (useEs3) "ES3" else "ES2"}"
                val fs = GlesShaderCatalog.shaderPair(program, useEs3 = useEs3).fragmentSource

                // Preserve existing submerged and above-water camera branches.
                assertTrue(
                    "$label must keep submerged fragment branch",
                    "if (vWorldPos.z <= uWaterHeight)" in fs,
                )
                assertTrue(
                    "$label must keep above-water camera branch",
                    "else if (uCameraPos.z > uWaterHeight)" in fs,
                )

                // No unattenuated fallback remains.
                assertFalse("$label must not leave unattenuated outCol = lit fallback", "outCol = lit;" in fs)
                assertFalse("$label must not leave unattenuated finalCol = lit fallback", "finalCol = lit;" in fs)

                val elseBranch = extractUnderwaterUpwardElseBranch(fs, label)

                // Guarded ray-plane intersection and bounded tWater.
                assertTrue(
                    "$label else branch must guard ray-plane denominator and clamp tWater to [0, 1]",
                    "$q float tWater = clamp((uWaterHeight - uCameraPos.z) / max(vWorldPos.z - uCameraPos.z, 1e-5), 0.0, 1.0);" in
                        elseBranch,
                )
                assertTrue(
                    "$label else branch must compute water-plane crossing point with $q precision",
                    "$q vec3 surfacePos = mix(uCameraPos, vWorldPos, tWater);" in elseBranch,
                )
                assertTrue(
                    "$label else branch must compute above-water air segment distance",
                    "$q float airDist = length(vWorldPos - surfacePos);" in elseBranch,
                )
                assertTrue(
                    "$label else branch must apply sky fog height attenuation from water surface",
                    "exp(-max(vWorldPos.z - uWaterHeight, 0.0) * max(uFogHeightFalloff, 0.0))" in elseBranch,
                )
                assertTrue(
                    "$label else branch must invoke applyWaterFog from uCameraPos to surfacePos",
                    "applyWaterFog(aboveCol, surfacePos, uCameraPos, uWaterHeight, uWaterFogColor, uWaterFogDensity, uWaterFogKS);" in
                        elseBranch,
                )

                // Color space consistency for sky fog in the underwater upward branch.
                if (program == GlesShaderProgramId.PRIM_UNLIT) {
                    if (useEs3) {
                        assertTrue(
                            "$label else branch must linearize uFogColor in ES3",
                            "mix(col, srgbToLinear(uFogColor), clamp(fogFactor, 0.0, 1.0))" in elseBranch,
                        )
                    } else {
                        assertTrue(
                            "$label else branch must keep sRGB uFogColor in ES2",
                            "mix(col, uFogColor, clamp(fogFactor, 0.0, 1.0))" in elseBranch,
                        )
                    }
                } else {
                    assertTrue(
                        "$label else branch must mix lit with fogTint over air segment",
                        "vec3 aboveCol = mix(lit, fogTint, clamp(fogFactor, 0.0, 1.0));" in elseBranch,
                    )
                }
            }
        }
    }

    @Test
    fun rayPlaneCrossingMathIsFiniteAndBoundedAcrossGrazingAndSurfaceEdgeCases() {
        data class Crossing(
            val tWater: Double,
            val surfaceZ: Double,
            val waterDist: Double,
            val airDist: Double,
        )

        fun computeCrossing(
            camX: Double,
            camZ: Double,
            fragX: Double,
            fragZ: Double,
            waterHeight: Double,
        ): Crossing {
            val denom = maxOf(fragZ - camZ, 1e-5)
            val tWater = ((waterHeight - camZ) / denom).coerceIn(0.0, 1.0)
            val sx = camX + (fragX - camX) * tWater
            val sz = camZ + (fragZ - camZ) * tWater
            val waterDist = sqrt((sx - camX) * (sx - camX) + (sz - camZ) * (sz - camZ))
            val airDist = sqrt((fragX - sx) * (fragX - sx) + (fragZ - sz) * (fragZ - sz))
            return Crossing(tWater, sz, waterDist, airDist)
        }

        val waterHeight = 20.0

        // 1. Typical underwater upward ray: camera at z=10, fragment at z=30, horizontal dx=20.
        val mid = computeCrossing(camX = 0.0, camZ = 10.0, fragX = 20.0, fragZ = 30.0, waterHeight = waterHeight)
        assertEquals(0.5, mid.tWater, 1e-9)
        assertEquals(waterHeight, mid.surfaceZ, 1e-9)
        assertEquals(mid.waterDist, mid.airDist, 1e-9)

        // 2. Near-horizontal grazing ray across the waterline: dz = 1e-7 < 1e-5 guard.
        val grazing =
            computeCrossing(
                camX = 0.0,
                camZ = waterHeight - 5e-8,
                fragX = 100.0,
                fragZ = waterHeight + 5e-8,
                waterHeight = waterHeight,
            )
        assertTrue("tWater must be finite", grazing.tWater.isFinite())
        assertTrue("tWater must be in [0, 1]", grazing.tWater in 0.0..1.0)
        assertTrue("waterDist must be finite and bounded", grazing.waterDist.isFinite() && grazing.waterDist <= 100.0 + 1e-6)
        assertTrue("airDist must be finite and bounded", grazing.airDist.isFinite() && grazing.airDist <= 100.0 + 1e-6)

        // 3. Camera exactly on the water surface (uCameraPos.z == uWaterHeight): tWater == 0, full air distance.
        val atSurface =
            computeCrossing(
                camX = 0.0,
                camZ = waterHeight,
                fragX = 30.0,
                fragZ = waterHeight + 40.0,
                waterHeight = waterHeight,
            )
        assertEquals(0.0, atSurface.tWater, 1e-9)
        assertEquals(0.0, atSurface.waterDist, 1e-9)
        assertEquals(50.0, atSurface.airDist, 1e-9)
    }
}
